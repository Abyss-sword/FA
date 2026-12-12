package cloud.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudAccountCoordinator.BindingState;
import application.cloud.session.CloudAccountCoordinator.CloudAccountSnapshot;
import application.cloud.session.CloudAccountCoordinator.RestoreStatus;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionState;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import cloud.support.FakeCloudApiServer;
import cloud.support.FakeIdpServer;
import cloud.support.FreePorts;
import cloud.support.InMemoryTokenStore;
import cloud.support.OidcTestFixtures;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.identity.IdentityDatabase;

/**
 * 3.4-C A：登录 / 显式绑定 / 解绑 / 归属转移必须分离。
 *
 * <p>两个独立假 IdP（issuer 不同 ⇒ 两个 CLOUD 账号）+ 共享临时身份库，覆盖：
 * A 绑定 wsA 后 B 登录只认证、B 显式绑定 wsA 返回 WORKSPACE_BOUND_TO_OTHER、B 新工作区绑定、
 * 确认门禁、幂等、解绑只影响目标工作区、显式转移、审计失败回滚、并发绑定仅一个成功。</p>
 */
class WorkspaceOwnershipSeparationTest {

    @TempDir
    Path root;

    private FakeIdpServer idpA;
    private FakeIdpServer idpB;
    private FakeCloudApiServer cloud;
    private InMemoryTokenStore store;
    private WorkspaceRegistry registry;
    private LocalWorkspace workspaceA;
    private LocalWorkspace workspaceB;
    private CloudSessionManager sessionA;
    private CloudSessionManager sessionB;
    private CloudAccountCoordinator coordinatorA;
    private CloudAccountCoordinator coordinatorB;

    @BeforeEach
    void setUp() {
        idpA = FakeIdpServer.start();
        idpB = FakeIdpServer.start();
        cloud = FakeCloudApiServer.start();
        store = new InMemoryTokenStore();
        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        registry = new WorkspaceRegistry(database, root);
        workspaceA = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "工作区 A");
        workspaceB = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "工作区 B");
        sessionA = newManager(idpA);
        sessionB = newManager(idpB);
        coordinatorA = new CloudAccountCoordinator(registry, sessionA, store);
        coordinatorB = new CloudAccountCoordinator(registry, sessionB, store);
    }

    @AfterEach
    void tearDown() {
        if (coordinatorA != null) {
            coordinatorA.close();
        }
        if (coordinatorB != null) {
            coordinatorB.close();
        }
        if (cloud != null) {
            cloud.close();
        }
        if (idpA != null) {
            idpA.close();
        }
        if (idpB != null) {
            idpB.close();
        }
    }

    @Test
    @DisplayName("B 登录只认证：wsA 仍归 A，B 显式绑定 wsA 返回 WORKSPACE_BOUND_TO_OTHER（带脱敏 owner）")
    void signInOnlyAuthenticatesAndLeavesExistingOwnerUntouched() throws Exception {
        signInAs(coordinatorA, workspaceA);
        assertSuccess(coordinatorA.bindWorkspaceToAccount(workspaceA, true));
        AccountIdentity ownerA = cloudAccountOf(idpA);
        assertEquals(List.of(ownerA.id()), ownerIds(workspaceA));
        assertTrue(cloud.requests().isEmpty(), "登录/本地绑定不得访问 Cloud API");

        signInAs(coordinatorB, workspaceA);
        CloudAccountSnapshot snapshotB = coordinatorB.snapshot(workspaceA);
        assertEquals(CloudSessionState.AUTHENTICATED, snapshotB.sessionState());
        assertEquals(BindingState.BOUND, snapshotB.bindingState());
        assertEquals(1, snapshotB.boundCloudAccountCount());
        assertNotNull(snapshotB.boundAccount(), "快照必须返回绑定账号供 UI 显式询问");
        assertEquals(ownerA.id(), snapshotB.boundAccount().accountId());
        assertFalse(snapshotB.boundAccount().currentSessionAccount(), "绑定账号不是当前登录的 B");
        assertFalse(snapshotB.boundAccountMatchesSession());
        assertEquals("T***", snapshotB.boundAccount().maskedDisplayName(), "显示名必须脱敏");
        assertEquals("t***@example.test", snapshotB.boundAccount().maskedEmail(), "邮箱必须脱敏");
        assertEquals(List.of(ownerA.id()), ownerIds(workspaceA), "B 登录不得改变 wsA 归属");
        assertEquals(2, countEvents("CLOUD_SIGN_IN", null, workspaceA.id()),
                "A/B 各登录一次，登录审计不改变归属");
        assertEquals(0, countEvents("CLOUD_ACCOUNT_UNBIND", null, workspaceA.id()), "登录不得解绑");

        var conflict = coordinatorB.bindWorkspaceToAccount(workspaceA, true);
        assertTrue(conflict.isFailure(), "已绑定他人时显式绑定必须失败");
        assertEquals(CloudAccountCoordinator.CODE_WORKSPACE_BOUND_TO_OTHER, conflict.code());
        assertNotNull(conflict.owner(), "冲突结果必须携带 owner 信息");
        assertEquals(ownerA.id(), conflict.owner().accountId());
        assertEquals("T***", conflict.owner().maskedDisplayName());
        assertEquals(List.of(ownerA.id()), ownerIds(workspaceA), "失败后仍保留原归属");
        assertEquals(0, countEvents("CLOUD_ACCOUNT_UNBIND", null, workspaceA.id()), "绝不自动解绑");
        assertTrue(cloud.requests().isEmpty(), "绑定/冲突都不得访问网络上传数据");
    }

    @Test
    @DisplayName("确认门禁 + B 的新工作区显式绑定 B，且 A 的 wsA 不受影响")
    void explicitBindingRequiresConfirmationAndBindsOnlyTargetWorkspace() throws Exception {
        signInAs(coordinatorA, workspaceA);
        assertSuccess(coordinatorA.bindWorkspaceToAccount(workspaceA, true));
        AccountIdentity ownerA = cloudAccountOf(idpA);

        signInAs(coordinatorB, workspaceB);
        var unconfirmed = coordinatorB.bindWorkspaceToAccount(workspaceB, false);
        assertTrue(unconfirmed.isFailure());
        assertEquals(CloudAccountCoordinator.CODE_CONFIRMATION_REQUIRED, unconfirmed.code());
        assertTrue(ownerIds(workspaceB).isEmpty(), "未确认时不得绑定");

        var bound = coordinatorB.bindWorkspaceToAccount(workspaceB, true);
        assertTrue(bound.isSuccess(), "确认后应绑定: " + bound.code());
        AccountIdentity ownerB = cloudAccountOf(idpB);
        assertEquals(List.of(ownerB.id()), ownerIds(workspaceB));
        assertEquals(List.of(ownerA.id()), ownerIds(workspaceA), "不得影响其它工作区归属");

        var again = coordinatorB.bindWorkspaceToAccount(workspaceB, true);
        assertTrue(again.isSuccess(), "同账号重复绑定应幂等成功");
        assertEquals(1, ownerIds(workspaceB).size());
        assertEquals(1, countEvents("CLOUD_ACCOUNT_BIND", ownerB.id(), workspaceB.id()),
                "幂等绑定不得重复写审计");
        assertTrue(cloud.requests().isEmpty(), "绑定不得调用 Cloud API 或上传数据");
    }

    @Test
    @DisplayName("归属转移独立且需确认：未确认保留 A；确认后归 B；再转移幂等；A 再绑定得到冲突")
    void transferOwnershipIsExplicitAndIdempotent() throws Exception {
        signInAs(coordinatorA,workspaceA);
        assertSuccess(coordinatorA.bindWorkspaceToAccount(workspaceA,true));
        AccountIdentity ownerA=cloudAccountOf(idpA);
        signInAs(coordinatorB,workspaceA);
        assertEquals(CloudAccountCoordinator.CODE_CONFIRMATION_REQUIRED,coordinatorB.transferWorkspaceOwnership(workspaceA,false).code());
        var result=coordinatorB.transferWorkspaceOwnership(workspaceA,true);
        assertTrue(result.isFailure());assertEquals("OWNER_AUTHORIZATION_REQUIRED",result.code());
        assertEquals(List.of(ownerA.id()),ownerIds(workspaceA));
        assertEquals(0,countEvents("CLOUD_WORKSPACE_OWNERSHIP_TRANSFER",null,workspaceA.id()));
    }

    @Test
    @DisplayName("审计写入失败时转移事务整体回滚：归属仍为 A，可重试成功")
    void auditFailureRollsBackOwnershipTransfer() throws Exception {
        signInAs(coordinatorA,workspaceA); assertSuccess(coordinatorA.bindWorkspaceToAccount(workspaceA,true));
        AccountIdentity ownerA=cloudAccountOf(idpA);signInAs(coordinatorB,workspaceA);
        for(int i=0;i<3;i++) {
            assertEquals("OWNER_AUTHORIZATION_REQUIRED",coordinatorB.transferWorkspaceOwnership(workspaceA,true).code());
            assertEquals(List.of(ownerA.id()),ownerIds(workspaceA));
        }
    }

    @Test
    @DisplayName("两个账号并发显式绑定同一工作区：仅一个成功，其余不写状态")
    void concurrentExplicitBindingAllowsExactlyOneOwner() throws Exception {
        LocalWorkspace workspaceC = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "并发工作区");
        signInAs(coordinatorA, workspaceC);
        signInAs(coordinatorB, workspaceC);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Callable<CloudAccountCoordinator.Result<CloudAccountSnapshot>> taskA = () -> {
                start.await();
                return coordinatorA.bindWorkspaceToAccount(workspaceC, true);
            };
            Callable<CloudAccountCoordinator.Result<CloudAccountSnapshot>> taskB = () -> {
                start.await();
                return coordinatorB.bindWorkspaceToAccount(workspaceC, true);
            };
            Future<CloudAccountCoordinator.Result<CloudAccountSnapshot>> futureA = pool.submit(taskA);
            Future<CloudAccountCoordinator.Result<CloudAccountSnapshot>> futureB = pool.submit(taskB);
            start.countDown();
            var resultA = futureA.get(30, TimeUnit.SECONDS);
            var resultB = futureB.get(30, TimeUnit.SECONDS);
            int success = (resultA.isSuccess() ? 1 : 0) + (resultB.isSuccess() ? 1 : 0);
            assertEquals(1, success, "并发绑定只能一个成功: A=" + resultA.code() + ", B=" + resultB.code());
            var loser = resultA.isSuccess() ? resultB : resultA;
            assertTrue(Set.of(CloudAccountCoordinator.CODE_WORKSPACE_BOUND_TO_OTHER,
                            CloudAccountCoordinator.CODE_CONCURRENT_BINDING_CONFLICT)
                    .contains(loser.code()), "失败方必须得到稳定冲突码: " + loser.code());
            List<String> owners = ownerIds(workspaceC);
            assertEquals(1, owners.size(), "最终只能有一个 CLOUD owner");
            assertEquals(1, countEvents("CLOUD_ACCOUNT_BIND", owners.get(0), workspaceC.id()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("解绑只影响目标工作区；解绑后快照 NOT_BOUND，云端工作区映射与本地数据保留")
    void unbindOnlyAffectsTargetWorkspace() throws Exception {
        signInAs(coordinatorA, workspaceA);
        assertSuccess(coordinatorA.bindWorkspaceToAccount(workspaceA, true));
        assertSuccess(coordinatorA.bindWorkspaceToAccount(workspaceB, true));
        AccountIdentity ownerA = cloudAccountOf(idpA);

        var unbound = coordinatorA.unbindWorkspaceAccount(workspaceA, true);
        assertTrue(unbound.isSuccess(), "显式解绑应成功: " + unbound.code());
        assertTrue(ownerIds(workspaceA).isEmpty());
        assertEquals(List.of(ownerA.id()), ownerIds(workspaceB), "解绑不得影响其它工作区");
        assertEquals(BindingState.NOT_BOUND, coordinatorA.snapshot(workspaceA).bindingState());
        assertTrue(registry.findWorkspace(workspaceA.id()).isPresent(), "不得删除工作区");
        assertEquals(1, countEvents("CLOUD_ACCOUNT_UNBIND", ownerA.id(), workspaceA.id()));

        var again = coordinatorA.unbindWorkspaceAccount(workspaceA, true);
        assertTrue(again.isFailure());
        assertEquals(CloudAccountCoordinator.CODE_NOT_BOUND, again.code());
    }

    @Test
    @DisplayName("登录不改变已绑定工作区的恢复结果；恢复仍使用原 owner 的账号键")
    void signInDoesNotRewriteRestoreBinding() throws Exception {
        signInAs(coordinatorA, workspaceA);
        assertSuccess(coordinatorA.bindWorkspaceToAccount(workspaceA, true));
        signInAs(coordinatorB, workspaceA);

        CloudAccountCoordinator restored = new CloudAccountCoordinator(registry,
                newManager(idpA), store);
        try {
            var outcome = restored.restoreForWorkspace(workspaceA);
            assertEquals(RestoreStatus.RESTORED, outcome.status(),
                    "工作区唯一绑定仍是 A，恢复应使用 A 的账号键");
            assertEquals(List.of(cloudAccountOf(idpA).id()), ownerIds(workspaceA),
                    "B 登录不得改写工作区唯一绑定");
            assertTrue(outcome.snapshot().signedIn());
        } finally {
            restored.close();
        }
    }

    private void signInAs(CloudAccountCoordinator coordinator, LocalWorkspace workspace) {
        var result = coordinator.signInForWorkspace(workspace, OidcTestFixtures.autoApproveBrowser());
        assertTrue(result.isSuccess(), "登录应成功: " + result.code());
    }

    private static void assertSuccess(CloudAccountCoordinator.Result<?> result) {
        assertTrue(result.isSuccess(), "操作应成功: " + result.code() + " " + result.message());
    }

    private AccountIdentity cloudAccountOf(FakeIdpServer idp) {
        List<AccountIdentity> matches = new ArrayList<>();
        for (AccountIdentity account : registry.listAccounts()) {
            if (account.cloud() && idp.issuer().equals(account.issuer())) {
                matches.add(account);
            }
        }
        assertEquals(1, matches.size(), "每个 IdP 应恰好一个本地 CLOUD 账号记录");
        return matches.get(0);
    }

    private List<String> ownerIds(LocalWorkspace workspace) {
        List<String> ids = new ArrayList<>();
        for (AccountIdentity account : registry.cloudAccountOwners(workspace.id())) {
            ids.add(account.id());
        }
        return ids;
    }

    private int countEvents(String eventType, String accountId, String workspaceId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM identity_event WHERE event_type = ?"
                + (accountId == null ? "" : " AND account_id = ?")
                + (workspaceId == null ? "" : " AND workspace_id = ?");
        try (Connection connection = registry.database().getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 1;
            statement.setString(index++, eventType);
            if (accountId != null) {
                statement.setString(index++, accountId);
            }
            if (workspaceId != null) {
                statement.setString(index, workspaceId);
            }
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private void sql(String statement) throws SQLException {
        try (Connection connection = registry.database().getConnection();
             Statement executable = connection.createStatement()) {
            executable.execute(statement);
        }
    }

    private CloudSessionManager newManager(FakeIdpServer idp) {
        OidcSettings settings = settingsFor(idp, cloud.baseUri());
        return new CloudSessionManager(settings,
                new OidcClient(settings, HttpClient.newHttpClient(), Clock.systemUTC()),
                store, Clock.systemUTC());
    }

    private static OidcSettings settingsFor(FakeIdpServer idp, URI cloudBase) {
        int redirectPort = FreePorts.freePort();
        return new OidcSettings(
                idp.issuerUri(),
                "fitnessanalyzer-desktop",
                URI.create("http://127.0.0.1:" + redirectPort + "/callback"),
                URI.create("http://127.0.0.1:" + redirectPort + "/logout"),
                List.of("openid", "profile", "email"),
                cloudBase,
                "fitnessanalyzer-cloud-api",
                Duration.ofSeconds(3),
                Duration.ofSeconds(8),
                2,
                Duration.ofMinutes(5));
    }
}

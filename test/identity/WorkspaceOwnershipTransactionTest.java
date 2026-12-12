package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.identity.IdentityDatabase;

/**
 * 3.4-C A：WorkspaceRegistry / IdentityDatabase 的云归属原子操作。
 *
 * <p>覆盖 BEGIN IMMEDIATE 单事务、事务内唯一 CLOUD owner 复查、审计与状态同事务、
 * 解绑只影响目标工作区、异常回滚归属不变、并发绑定仅一个成功与稳定错误码。</p>
 */
class WorkspaceOwnershipTransactionTest {

    @TempDir
    Path tempDir;

    private Path root;
    private WorkspaceRegistry registry;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        registry = new WorkspaceRegistry(database, root);
    }

    @Test
    @DisplayName("绑定：未绑定→绑定；同账号幂等；他人→WORKSPACE_BOUND_TO_OTHER 且不解绑")
    void bindIsAtomicIdempotentAndNeverUnbindsOthers() throws Exception {
        LocalWorkspace workspace = workspace("绑定工作区");
        AccountIdentity first = cloudAccount("first");
        AccountIdentity second = cloudAccount("second");

        WorkspaceRegistry.CloudOwnershipOutcome bound =
                registry.bindCloudAccountOwner(first.id(), workspace.id());
        assertTrue(bound.success(), String.valueOf(bound.code()));
        assertTrue(bound.changed());
        assertEquals(List.of(first.id()), ownerIds(workspace));
        assertEquals(1, countEvents("CLOUD_ACCOUNT_BIND", first.id(), workspace.id()));

        WorkspaceRegistry.CloudOwnershipOutcome again =
                registry.bindCloudAccountOwner(first.id(), workspace.id());
        assertTrue(again.success(), "同账号重复绑定必须幂等成功");
        assertFalse(again.changed());
        assertEquals(List.of(first.id()), ownerIds(workspace));
        assertEquals(1, countEvents("CLOUD_ACCOUNT_BIND", first.id(), workspace.id()),
                "幂等绑定不得重复写审计");

        WorkspaceRegistry.CloudOwnershipOutcome conflict =
                registry.bindCloudAccountOwner(second.id(), workspace.id());
        assertFalse(conflict.success());
        assertEquals(WorkspaceRegistry.CODE_WORKSPACE_BOUND_TO_OTHER, conflict.code());
        assertNotNull(conflict.previousOwner(), "冲突结果必须携带现 owner");
        assertEquals(first.id(), conflict.previousOwner().id());
        assertEquals(List.of(first.id()), ownerIds(workspace), "失败不得改动原归属");
        assertEquals(0, countEvents("CLOUD_ACCOUNT_UNBIND", first.id(), workspace.id()),
                "绝不自动解绑");
    }

    @Test
    @DisplayName("解绑只影响目标工作区，审计同事务，未绑定返回 NOT_BOUND")
    void unbindOnlyAffectsTargetWorkspace() throws Exception {
        LocalWorkspace firstWorkspace = workspace("工作区一");
        LocalWorkspace secondWorkspace = workspace("工作区二");
        AccountIdentity account = cloudAccount("owner");
        registry.bindCloudAccountOwner(account.id(), firstWorkspace.id());
        registry.bindCloudAccountOwner(account.id(), secondWorkspace.id());

        WorkspaceRegistry.CloudOwnershipOutcome unbound =
                registry.unbindCloudAccountOwner(account.id(), firstWorkspace.id());
        assertTrue(unbound.success(), String.valueOf(unbound.code()));
        assertTrue(ownerIds(firstWorkspace).isEmpty());
        assertEquals(List.of(account.id()), ownerIds(secondWorkspace), "解绑不得影响其它工作区");
        assertEquals(1, countEvents("CLOUD_ACCOUNT_UNBIND", account.id(), firstWorkspace.id()));
        assertTrue(registry.findWorkspace(firstWorkspace.id()).isPresent(), "解绑不得删除工作区");

        WorkspaceRegistry.CloudOwnershipOutcome again =
                registry.unbindCloudAccountOwner(account.id(), firstWorkspace.id());
        assertFalse(again.success());
        assertEquals(WorkspaceRegistry.CODE_NOT_BOUND, again.code());
        assertEquals(1, countEvents("CLOUD_ACCOUNT_UNBIND", account.id(), firstWorkspace.id()));
    }

    @Test
    @DisplayName("转移：单事务改 owner 并写 from/to 审计；同账号幂等；未绑定 NOT_BOUND")
    void transferIsAtomicAuditedAndIdempotent() throws Exception {
        LocalWorkspace workspace=workspace("Owned workspace");
        AccountIdentity previous=cloudAccount("previous"), next=cloudAccount("next");
        assertTrue(registry.bindCloudAccountOwner(previous.id(),workspace.id()).success());
        var result=registry.transferCloudAccountOwnership(workspace.id(),next.id());
        assertFalse(result.success());assertEquals("OWNER_AUTHORIZATION_REQUIRED",result.code());
        assertEquals(List.of(previous.id()),ownerIds(workspace));
        assertEquals(0,countEvents("CLOUD_WORKSPACE_OWNERSHIP_TRANSFER",null,workspace.id()));
        var same=registry.transferCloudAccountOwnership(workspace.id(),previous.id());
        assertTrue(same.success());assertFalse(same.changed());
        registry.recordCloudOwnership(workspace.id(),previous.id(),"remote-id");
        assertTrue(registry.unbindCloudAccountOwner(previous.id(),workspace.id()).success());
        var bypass=registry.bindCloudAccountOwner(next.id(),workspace.id());
        assertFalse(bypass.success());assertEquals("CLOUD_OWNERSHIP_TRANSFER_UNAVAILABLE",bypass.code());
        assertTrue(ownerIds(workspace).isEmpty());
        assertTrue(registry.bindCloudAccountOwner(previous.id(),workspace.id()).success());
    }

    @Test
    @DisplayName("异常回滚：审计写失败时绑定/转移整体回滚，原归属不变且可重试")
    void auditFailureRollsBackOwnershipChanges() throws Exception {
        LocalWorkspace workspace = workspace("回滚工作区");
        AccountIdentity previous = cloudAccount("previous");
        AccountIdentity next = cloudAccount("next");
        registry.bindCloudAccountOwner(previous.id(), workspace.id());

        sql("CREATE TRIGGER fail_transfer_audit BEFORE INSERT ON identity_event "
                + "WHEN NEW.event_type = 'CLOUD_WORKSPACE_OWNERSHIP_TRANSFER' "
                + "BEGIN SELECT RAISE(ABORT, 'audit unavailable'); END");
        try {
            WorkspaceRegistry.CloudOwnershipOutcome failed =
                    registry.transferCloudAccountOwnership(workspace.id(), next.id());
            assertFalse(failed.success());
            assertEquals("OWNER_AUTHORIZATION_REQUIRED", failed.code());
            assertEquals(List.of(previous.id()), ownerIds(workspace), "审计失败必须回滚归属");
            assertEquals(0, countEvents("CLOUD_WORKSPACE_OWNERSHIP_TRANSFER", null, workspace.id()));
        } finally {
            sql("DROP TRIGGER fail_transfer_audit");
        }
        assertFalse(registry.transferCloudAccountOwnership(workspace.id(), next.id()).success());
        assertEquals(List.of(previous.id()), ownerIds(workspace));

        LocalWorkspace fresh = workspace("回滚绑定工作区");
        AccountIdentity owner = cloudAccount("bind-fail");
        sql("CREATE TRIGGER fail_bind_audit BEFORE INSERT ON identity_event "
                + "WHEN NEW.event_type = 'CLOUD_ACCOUNT_BIND' "
                + "BEGIN SELECT RAISE(ABORT, 'audit unavailable'); END");
        try {
            WorkspaceRegistry.CloudOwnershipOutcome failed =
                    registry.bindCloudAccountOwner(owner.id(), fresh.id());
            assertFalse(failed.success());
            assertEquals(WorkspaceRegistry.CODE_IDENTITY_ERROR, failed.code());
            assertTrue(ownerIds(fresh).isEmpty(), "审计失败必须回滚绑定");
        } finally {
            sql("DROP TRIGGER fail_bind_audit");
        }
        assertTrue(registry.bindCloudAccountOwner(owner.id(), fresh.id()).success());
        assertEquals(List.of(owner.id()), ownerIds(fresh));
    }

    @Test
    @DisplayName("并发绑定同一工作区：仅一个成功，其余稳定冲突，最终唯一 owner")
    void concurrentBindingAllowsExactlyOneOwner() throws Exception {
        LocalWorkspace workspace = workspace("并发工作区");
        AccountIdentity first = cloudAccount("concurrent-first");
        AccountIdentity second = cloudAccount("concurrent-second");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Callable<WorkspaceRegistry.CloudOwnershipOutcome> taskFirst = () -> {
                start.await();
                return registry.bindCloudAccountOwner(first.id(), workspace.id());
            };
            Callable<WorkspaceRegistry.CloudOwnershipOutcome> taskSecond = () -> {
                start.await();
                return registry.bindCloudAccountOwner(second.id(), workspace.id());
            };
            Future<WorkspaceRegistry.CloudOwnershipOutcome> futureFirst = pool.submit(taskFirst);
            Future<WorkspaceRegistry.CloudOwnershipOutcome> futureSecond = pool.submit(taskSecond);
            start.countDown();
            WorkspaceRegistry.CloudOwnershipOutcome resultFirst = futureFirst.get(30, TimeUnit.SECONDS);
            WorkspaceRegistry.CloudOwnershipOutcome resultSecond = futureSecond.get(30, TimeUnit.SECONDS);
            int success = (resultFirst.success() ? 1 : 0) + (resultSecond.success() ? 1 : 0);
            assertEquals(1, success, "并发绑定只能一个成功: "
                    + resultFirst.code() + "/" + resultSecond.code());
            WorkspaceRegistry.CloudOwnershipOutcome loser = resultFirst.success()
                    ? resultSecond : resultFirst;
            assertTrue(Set.of(WorkspaceRegistry.CODE_WORKSPACE_BOUND_TO_OTHER,
                            WorkspaceRegistry.CODE_CONCURRENT_BINDING_CONFLICT)
                    .contains(loser.code()), "失败方必须得到稳定冲突码: " + loser.code());
            List<String> owners = ownerIds(workspace);
            assertEquals(1, owners.size(), "最终只能有一个 CLOUD owner");
            assertEquals(1, countEvents("CLOUD_ACCOUNT_BIND", owners.get(0), workspace.id()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("稳定错误码：非云账号、工作区不存在/未验证、账号不存在")
    void stableValidationCodes() throws Exception {
        LocalWorkspace workspace = workspace("校验工作区");
        AccountIdentity local = registry.createLocalAccount("本地账号");
        AccountIdentity cloud = cloudAccount("validation");

        WorkspaceRegistry.CloudOwnershipOutcome notCloud =
                registry.bindCloudAccountOwner(local.id(), workspace.id());
        assertEquals(WorkspaceRegistry.CODE_ACCOUNT_NOT_CLOUD, notCloud.code());

        WorkspaceRegistry.CloudOwnershipOutcome missingWorkspace =
                registry.bindCloudAccountOwner(cloud.id(), "ws-missing");
        assertEquals(WorkspaceRegistry.CODE_WORKSPACE_NOT_FOUND, missingWorkspace.code());

        WorkspaceRegistry.CloudOwnershipOutcome missingAccount =
                registry.bindCloudAccountOwner("acc-missing", workspace.id());
        assertEquals(WorkspaceRegistry.CODE_ACCOUNT_NOT_FOUND, missingAccount.code());

        LocalWorkspace provisioning = registry.createWorkspace("未验证工作区", null);
        WorkspaceRegistry.CloudOwnershipOutcome notVerified =
                registry.bindCloudAccountOwner(cloud.id(), provisioning.id());
        assertEquals(WorkspaceRegistry.CODE_WORKSPACE_NOT_VERIFIED, notVerified.code());
        assertTrue(ownerIds(provisioning).isEmpty());

        WorkspaceRegistry.CloudOwnershipOutcome unbindMissing =
                registry.unbindCloudAccountOwner(cloud.id(), workspace.id());
        assertEquals(WorkspaceRegistry.CODE_NOT_BOUND, unbindMissing.code());
    }

    private LocalWorkspace workspace(String name) {
        return WorkspaceBootstrap.createDefaultWorkspace(registry, null, name);
    }

    private AccountIdentity cloudAccount(String subject) {
        return registry.createAccount(AccountIdentity.KIND_CLOUD, "Cloud " + subject,
                subject + "@example.test", subject, "https://idp.example.test");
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

    private String eventDetail(String eventType, String accountId, String workspaceId)
            throws SQLException {
        try (Connection connection = registry.database().getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT detail FROM identity_event WHERE event_type = ? AND account_id = ? "
                             + "AND workspace_id = ? ORDER BY occurred_at DESC LIMIT 1")) {
            statement.setString(1, eventType);
            statement.setString(2, accountId);
            statement.setString(3, workspaceId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void sql(String statement) throws SQLException {
        try (Connection connection = registry.database().getConnection();
             Statement executable = connection.createStatement()) {
            executable.execute(statement);
        }
    }
}

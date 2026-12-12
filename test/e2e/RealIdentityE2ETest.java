package e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.cloud.CloudTokens;
import application.cloud.api.CloudAccount;
import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiErrorCode;
import application.cloud.api.CloudApiResult;
import application.cloud.api.CloudAuditEvent;
import application.cloud.api.CloudDevice;
import application.cloud.api.CloudWorkspace;
import application.cloud.oidc.AccountKeys;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;
import application.cloud.oidc.JwtVerifier;
import application.cloud.oidc.JwksClient;
import application.cloud.oidc.OidcProviderMetadata;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionSnapshot;
import application.cloud.session.CloudSessionState;
import application.cloud.session.SignOutResult;
import cloud.support.FreePorts;
import cloud.support.InMemoryTokenStore;
import e2e.support.CloudHttp;
import e2e.support.E2EContext;
import e2e.support.KeycloakPasswordResetDriver;
import e2e.support.LocalWorkspaceFixture;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

/**
 * 3.5-R 真实端到端认证验收（按 3.4-C/3.4-D 现行 DeviceSession 契约）。
 *
 * <p>与 3.4-B 旧契约的差异：workspace 范围端点要求 {@code X-Device-Key}，且服务端必须存在
 * 与 JWT sid 绑定的 ACTIVE 设备会话；设备登记请求体必须携带客户端生成的稳定 UUID
 * {@code deviceKey}。本类因此先用真实登录登记稳定设备会话，再做工作区/设备/越权/解绑/
 * 登出断言；撤销与登出一律使用独立登录的独立设备会话，并断言旧会话失效而其它设备会话
 * 不受影响（不放宽、不 @Disabled、不 assumeFalse）。</p>
 *
 * <p>真实 localhost Keycloak 26.8 + MailHog + Cloud Server 8081 + PostgreSQL。运行条件
 * {@code FA_E2E=1}，且本地认证环境/云服务已启动。所有账号为每次运行新建/既有真实账号；
 * 证据只输出布尔/状态/HTTP 状态，不打印令牌、密码、验证链接或 subject。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RealIdentityE2ETest {

    private static final String PLATFORM = "WINDOWS";
    private static final String CLOUD = E2EContext.CLOUD_API.toString();

    private static E2EContext ctx;
    private static CloudHttp cloudHttp;

    /** 账号 A 主设备会话（稳定 deviceKey + 当前登录 sid）。 */
    private static String deviceKeyA;
    private static String deviceSessionIdA;
    /** 账号 B 自己的云工作区与设备会话（用于证明越权 403 不是因为 B 没有有效会话）。 */
    private static String cloudWorkspaceIdB;
    private static String deviceKeyB;

    @BeforeAll
    static void requireEnvironment() {
        assumeTrue("1".equals(System.getenv("FA_E2E")), "FA_E2E != 1，跳过真实端到端认证验收");
        ctx = E2EContext.get();
        cloudHttp = new CloudHttp();
        E2EContext.evidence("env", "issuer=" + ctx.settings.issuer() + " cloud=" + CLOUD
                + " mailhog=" + E2EContext.MAILHOG);
    }

    @Test
    @Order(1)
    @DisplayName("真实 Keycloak discovery/JWKS（非 mock）")
    void realKeycloakDiscoveryIsNotMock() {
        OidcSettings settings = ctx.settings;
        assertEquals(E2EContext.ISSUER, settings.issuer().toString());
        OidcProviderMetadata metadata = ctx.oidc.metadata();
        assertEquals(settings.issuer().toString(), metadata.issuer().toString());
        assertEquals("127.0.0.1", metadata.jwksUri().getHost());
        assertEquals(8180, metadata.jwksUri().getPort());
        JwksClient jwks = new JwksClient(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10)).build(), Duration.ofSeconds(10), 2);
        JwksClient.JwkSet keys = jwks.fetch(metadata.jwksUri());
        assertFalse(keys.keys().isEmpty(), "真实 Keycloak JWKS 必须非空");
        assertNotNull(metadata.revocationEndpoint(), "Keycloak 必须提供 revocation 端点");
        assertNotNull(metadata.endSessionEndpoint(), "Keycloak 必须提供 end_session 端点");
        E2EContext.evidence("discovery", "issuer/authorization/token/jwks/revocation/endSession 均来自 "
                + settings.issuer() + "；jwks keys=" + keys.keys().size());
    }

    @Test
    @Order(2)
    @DisplayName("真实注册→MailHog 邮箱验证→PKCE 登录并校验令牌")
    void registersNewAccountThroughRealKeycloakAndVerifiesEmail() {
        AuthorizationResult result = ctx.registerAccountA();
        assertEquals(ctx.settings.issuer().toString(), result.issuer());
        assertTrue(result.subject() != null && !result.subject().isBlank(), "真实 Keycloak subject 非空");
        assertEquals(AccountKeys.derive(result.issuer(), result.subject()), result.accountKey(),
                "accountKey 必须由 issuer+sub 派生");
        assertEquals(ctx.emailA, result.email(), "ID Token email 必须等于注册邮箱");
        assertEquals("true", String.valueOf(result.idToken().claims().get("email_verified")),
                "邮箱必须已在真实 Keycloak 完成验证");
        JwtVerifier.VerifiedJwt access = ctx.oidc.verifyAccessToken(result.tokens().accessToken());
        assertTrue(access.audience().contains(ctx.settings.cloudApiAudience()),
                "access token aud 必须含 fitnessanalyzer-cloud-api");
        assertEquals(ctx.settings.clientId(), access.authorizedParty(), "azp 必须是桌面 public client");
        assertTrue(ctx.mailbox.countFor(ctx.emailA) >= 1, "MailHog 必须收到真实验证邮件");
        String verifyLink = ctx.mailbox.awaitLink(ctx.emailA, "action-token", "Verify");
        URI linkUri = URI.create(verifyLink);
        assertEquals("127.0.0.1", linkUri.getHost(), "验证链接必须指向真实本地 Keycloak");
        assertEquals(8180, linkUri.getPort(), "验证链接必须来自 Keycloak 8180");
        E2EContext.evidence("register+verify", "issuerMatch=true audContainsCloud=true azpMatch=true "
                + "emailVerified=true mailhogMessages=" + ctx.mailbox.countFor(ctx.emailA)
                + " accountKeyDerived=true");
    }

    @Test
    @Order(3)
    @DisplayName("真实忘记密码邮件→设置新密码；旧密码失败、新密码成功")
    void passwordResetThroughRealKeycloakEmail() {
        new KeycloakPasswordResetDriver(ctx.settings, ctx.mailbox)
                .resetPassword(ctx.emailA, ctx.emailA, ctx.passwordAUpdated);
        int oldStatus = ctx.passwordGrantStatus(ctx.emailA, ctx.passwordA);
        int newStatus = ctx.passwordGrantStatus(ctx.emailA, ctx.passwordAUpdated);
        assertTrue(oldStatus == 400 || oldStatus == 401,
                "旧密码必须被 Keycloak 拒绝（invalid_grant，实际 HTTP " + oldStatus + "）");
        assertEquals(200, newStatus, "新密码必须能真实登录 Keycloak");
        E2EContext.evidence("password-reset", "mailhogResetMail=true oldPasswordStatus=" + oldStatus
                + " newPasswordStatus=" + newStatus);
    }

    @Test
    @Order(4)
    @DisplayName("真实登录→CloudSession AUTHENTICATED→账号查询与 PATCH 显示名")
    void signInCreatesCloudAccountAndProfileUpdateWorks() {
        CloudSessionManager session = CloudSessionManager.configured(ctx.settings, ctx.tokenStoreA);
        ctx.sessionA = E2EContext.signIn(session, ctx.emailA, ctx.passwordAUpdated);
        CloudSessionSnapshot snapshot = session.snapshot();
        assertEquals(CloudSessionState.AUTHENTICATED, snapshot.state());
        assertEquals(ctx.registrationA.accountKey(), snapshot.accountKey(),
                "session accountKey 必须与真实登录的 issuer+sub 一致");
        assertTrue(snapshot.hasRefreshToken(), "登录后必须持有 refresh_token");

        CloudApiClient api = session.cloudApiClient();
        CloudApiResult<CloudAccount> me = api.account();
        assertEquals(200, me.httpStatus());
        assertTrue(me.isSuccess(), "GET /v1/accounts/me 必须成功");
        assertNotNull(me.value().id());
        assertEquals("ACTIVE", me.value().status());
        ctx.cloudAccountIdA = me.value().id();
        CloudApiResult<CloudAccount> again = api.account();
        assertTrue(again.isSuccess());
        assertEquals(ctx.cloudAccountIdA, again.value().id(), "issuer+sub 必须映射到稳定 FA 账号");

        String displayName = "E2E Account A " + ctx.stamp;
        CloudApiResult<CloudAccount> patched = api.updateDisplayName(displayName);
        assertEquals(200, patched.httpStatus());
        assertTrue(patched.isSuccess());
        assertEquals(displayName, patched.value().displayName());
        CloudApiResult<CloudAccount> after = api.account();
        assertEquals(displayName, after.value().displayName(), "PATCH 必须持久化");
        ctx.displayNameA = displayName;
        E2EContext.evidence("sign-in+account", "state=AUTHENTICATED accountStatus=ACTIVE "
                + "accountsMeStatus=" + me.httpStatus() + " patchStatus=" + patched.httpStatus()
                + " accountKeyMatchesRegistration=true");
    }

    @Test
    @Order(5)
    @DisplayName("绑定工作区：无 X-Device-Key=403；登记稳定设备会话 201/幂等 200 后 GET 可读")
    void workspaceRegistrationRequiresActiveDeviceSession() {
        CloudApiClient api = ctx.sessionA.cloudApiClient();
        ctx.clientWorkspaceIdA = "e2e-ws-" + UUID.randomUUID();
        CloudApiResult<CloudWorkspace> created = api.registerWorkspace(ctx.clientWorkspaceIdA,
                "E2E Workspace A", 20);
        assertEquals(201, created.httpStatus());
        assertTrue(created.isSuccess());
        assertEquals(20, created.value().schemaVersion());
        assertEquals(ctx.clientWorkspaceIdA, created.value().clientWorkspaceId());
        ctx.cloudWorkspaceIdA = created.value().id();
        assertNotNull(ctx.cloudWorkspaceIdA);

        // 现行契约：workspace 范围端点必须带 X-Device-Key，且存在 ACTIVE 设备会话。
        CloudApiResult<CloudWorkspace> withoutDevice = api.getWorkspace(ctx.cloudWorkspaceIdA);
        assertTrue(withoutDevice.isFailure(), "缺少 X-Device-Key 时工作区请求不得成功");
        assertEquals(403, withoutDevice.httpStatus(),
                "缺少 X-Device-Key 必须 403 device_not_active（不得回退到旧的无设备契约）");

        // 设备登记是 bootstrap 端点：请求体携带客户端生成的稳定 UUID deviceKey。
        deviceKeyA = UUID.randomUUID().toString();
        CloudApiResult<CloudDevice> registered = api.registerDevice(ctx.cloudWorkspaceIdA,
                deviceKeyA, "E2E Desktop A", PLATFORM);
        assertEquals(201, registered.httpStatus(), "首次登记设备会话必须 201");
        assertTrue(registered.isSuccess());
        ctx.deviceIdA = registered.value().id();
        deviceSessionIdA = registered.value().sessionId();
        assertNotNull(ctx.deviceIdA);
        assertNotNull(deviceSessionIdA, "设备登记响应必须含 sessionId");
        assertEquals(deviceKeyA, registered.value().deviceKey(), "响应必须回显稳定 deviceKey");
        assertEquals("ACTIVE", registered.value().state());

        CloudApiResult<CloudDevice> repeatedDevice = api.registerDevice(ctx.cloudWorkspaceIdA,
                deviceKeyA, "E2E Desktop A", PLATFORM);
        assertEquals(200, repeatedDevice.httpStatus(), "同一登录重复登记设备必须幂等 200");
        assertEquals(ctx.deviceIdA, repeatedDevice.value().id(), "重复登记必须返回同一稳定 deviceId");
        assertEquals(deviceSessionIdA, repeatedDevice.value().sessionId(),
                "同一 sid 重复登记必须返回同一 DeviceSession");

        CloudApiClient deviceApi = api.withDeviceKey(deviceKeyA);
        CloudApiResult<CloudWorkspace> fetched = deviceApi.getWorkspace(ctx.cloudWorkspaceIdA);
        assertEquals(200, fetched.httpStatus(), "带设备头读取工作区必须 200");
        assertEquals(ctx.cloudWorkspaceIdA, fetched.value().id());
        CloudApiResult<CloudWorkspace> repeated = api.registerWorkspace(ctx.clientWorkspaceIdA,
                "E2E Workspace A", 20);
        assertEquals(200, repeated.httpStatus());
        assertEquals(ctx.cloudWorkspaceIdA, repeated.value().id(), "重复注册必须幂等返回同一服务端 id");
        CloudApiResult<List<CloudWorkspace>> list = deviceApi.listWorkspaces();
        assertTrue(list.isSuccess());
        assertTrue(list.value().stream().anyMatch(ws -> ctx.cloudWorkspaceIdA.equals(ws.id())));
        E2EContext.evidence("workspace-device", "createStatus=201 noDeviceStatus=403 deviceRegister=201 "
                + "repeatDeviceStatus=200 repeatWorkspaceStatus=200 getStatus=200 schemaVersion=20 "
                + "stableDeviceId=true");
    }

    @Test
    @Order(6)
    @DisplayName("独立设备会话登记/撤销：旧会话 API 403 + refresh invalid_grant；主设备会话与账号不受影响")
    void independentDeviceSessionCanBeRevokedWithoutAffectingMainSession() {
        InMemoryTokenStore storeA2 = new InMemoryTokenStore();
        CloudSessionManager sessionA2 = E2EContext.signIn(
                CloudSessionManager.configured(ctx.settings, storeA2),
                ctx.emailA, ctx.passwordAUpdated);
        assertEquals(CloudSessionState.AUTHENTICATED, sessionA2.state());
        String accountKeyA2 = sessionA2.snapshot().accountKey();
        assertEquals(ctx.registrationA.accountKey(), accountKeyA2);
        CloudTokens tokensA2 = ctx.tokensOf(storeA2, accountKeyA2);
        String accessA1 = ctx.sessionA.acquire(false).accessToken();
        String accessA2 = sessionA2.acquire(false).accessToken();
        assertNotEquals(accessA1, accessA2, "两个独立登录必须产生不同访问令牌");

        String deviceKeyA2 = UUID.randomUUID().toString();
        CloudApiClient apiA2 = sessionA2.cloudApiClient();
        CloudApiResult<CloudDevice> registered = apiA2.registerDevice(ctx.cloudWorkspaceIdA,
                deviceKeyA2, "E2E Device A2", PLATFORM);
        assertEquals(201, registered.httpStatus(), "第二个独立设备会话必须登记成功");
        String deviceIdA2 = registered.value().id();
        String deviceSessionIdA2 = registered.value().sessionId();
        assertNotNull(deviceIdA2);
        assertNotEquals(ctx.deviceIdA, deviceIdA2, "不同 deviceKey 必须是不同设备");
        assertNotEquals(deviceSessionIdA, deviceSessionIdA2, "独立登录必须登记独立 sid 的 DeviceSession");
        CloudApiClient deviceApiA2 = apiA2.withDeviceKey(deviceKeyA2);
        assertEquals(200, deviceApiA2.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus());

        CloudApiClient deviceApiA1 = ctx.sessionA.cloudApiClient().withDeviceKey(deviceKeyA);
        List<CloudDevice> before = deviceApiA1.listDevices(ctx.cloudWorkspaceIdA).value();
        assertTrue(before.stream().anyMatch(device -> deviceIdA2.equals(device.id())
                && "ACTIVE".equals(device.state())), "登记后 A2 设备必须 ACTIVE");
        assertTrue(before.stream().anyMatch(device -> ctx.deviceIdA.equals(device.id())
                && "ACTIVE".equals(device.state())), "主设备必须仍 ACTIVE");

        assertEquals(204, deviceApiA1.revokeDevice(ctx.cloudWorkspaceIdA, deviceIdA2).httpStatus(),
                "撤销独立设备会话必须 204");
        assertEquals(403, deviceApiA2.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(),
                "撤销后旧设备会话的 API 必须 403");
        CloudHttp.Refreshed refreshed = cloudHttp.refresh(ctx.settings.issuer(),
                ctx.settings.clientId(), tokensA2.refreshToken());
        assertEquals(400, refreshed.status(), "撤销后旧会话 refresh_token 必须被 Keycloak 拒绝");
        assertEquals("invalid_grant", refreshed.errorCode());

        assertEquals(204, deviceApiA1.revokeDevice(ctx.cloudWorkspaceIdA, deviceIdA2).httpStatus(),
                "重复撤销必须幂等 204");
        List<CloudDevice> after = deviceApiA1.listDevices(ctx.cloudWorkspaceIdA).value();
        assertTrue(after.stream().anyMatch(device -> deviceIdA2.equals(device.id())
                && "REVOKED".equals(device.state())), "A2 设备必须为 REVOKED");
        assertTrue(after.stream().anyMatch(device -> ctx.deviceIdA.equals(device.id())
                && "ACTIVE".equals(device.state())), "A1 主设备必须仍 ACTIVE");
        assertEquals(200, deviceApiA1.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(),
                "撤销 A2 不得影响主设备会话");
        assertEquals(200, ctx.sessionA.cloudApiClient().account().httpStatus());
        E2EContext.evidence("device-session-lifecycle", "A2.register=201 distinctSession=true "
                + "A2.revoke=204 A2.api=403 A2.refresh=400/invalid_grant repeatRevoke=204 "
                + "A1.api=200 A1.state=ACTIVE A2.state=REVOKED");
    }

    @Test
    @Order(7)
    @DisplayName("刷新→轮换：access token 变化、refresh 轮换、状态保持 AUTHENTICATED、设备会话与 Cloud API 继续可用")
    void refreshRotatesTokensAndCloudApiStillWorks() {
        CloudSessionManager session = ctx.sessionA;
        String accountKey = session.snapshot().accountKey();
        CloudTokens before = ctx.tokensOf(ctx.tokenStoreA, accountKey);
        CloudSessionSnapshot refreshed = session.refreshNow();
        assertEquals(CloudSessionState.AUTHENTICATED, refreshed.state());
        assertTrue(refreshed.hasRefreshToken());
        CloudTokens after = ctx.tokensOf(ctx.tokenStoreA, accountKey);
        assertFalse(before.accessToken().equals(after.accessToken()), "刷新后 access token 必须变化");
        boolean refreshRotated = after.refreshToken() != null
                && !java.util.Objects.equals(before.refreshToken(), after.refreshToken());
        ctx.oidc.verifyAccessToken(after.accessToken());

        CloudApiClient.Lease forced = session.acquire(true);
        assertNotNull(forced.accessToken());
        assertEquals(CloudSessionState.AUTHENTICATED, session.state());
        CloudTokens afterForced = ctx.tokensOf(ctx.tokenStoreA, accountKey);
        assertFalse(after.accessToken().equals(afterForced.accessToken()),
                "acquire(true) 必须强制刷新出新的 access token");

        CloudApiResult<CloudAccount> me = session.cloudApiClient().account();
        assertEquals(200, me.httpStatus());
        assertEquals(ctx.cloudAccountIdA, me.value().id());
        // 设备会话与 sid 绑定，不随 access token 轮换丢失：轮换后工作区仍可读。
        assertEquals(200, session.cloudApiClient().withDeviceKey(deviceKeyA)
                .getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(), "令牌轮换后设备会话必须仍有效");
        E2EContext.evidence("refresh-rotation", "accessTokenChanged=true refreshTokenRotated="
                + refreshRotated + " forcedRefreshChanged=true state=AUTHENTICATED apiStatus=200 "
                + "workspaceAfterRotation=200");
    }

    @Test
    @Order(8)
    @DisplayName("云服务不可用：session 进入 OFFLINE_SESSION/SERVICE_UNAVAILABLE，本地训练/照片仍可读，恢复后可用")
    void offlineModeKeepsLocalDataAndRecovers(@TempDir Path tempDir) {
        CloudSessionManager session = ctx.sessionA;
        int deadPort = FreePorts.freePort();
        CloudApiClient offline = new CloudApiClient(URI.create("http://127.0.0.1:" + deadPort), session,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                Duration.ofSeconds(2), CloudApiClient.CLIENT_VERSION, session::onCloudUnavailable);
        CloudApiResult<CloudAccount> failed = offline.account();
        assertTrue(failed.isFailure());
        assertEquals(CloudApiErrorCode.NETWORK_ERROR, failed.error().code());
        assertTrue(session.state() == CloudSessionState.OFFLINE_SESSION
                        || session.state() == CloudSessionState.SERVICE_UNAVAILABLE,
                "云服务不可用时 session 必须进入 OFFLINE_SESSION/SERVICE_UNAVAILABLE，实际="
                        + session.state());

        try (LocalWorkspaceFixture fixture = LocalWorkspaceFixture.create(tempDir)) {
            assertNotNull(fixture.readTraining("A"), "离线时本地训练会话必须仍可读");
            assertEquals("photo-A", fixture.readPhoto("A"), "离线时本地照片必须仍可解密读取");
            assertEquals("{\"tag\":\"A\"}", fixture.readDraftTag("A"));
            E2EContext.evidence("offline-local", "trainingReadable=true photoReadable=true "
                    + "draftReadable=true dbPathUnderWorkspace="
                    + fixture.databasePath().toAbsolutePath().normalize()
                    .startsWith(fixture.workspaceA.directory().toAbsolutePath().normalize()));
        }

        CloudSessionSnapshot recovered = session.refreshNow();
        assertEquals(CloudSessionState.AUTHENTICATED, recovered.state());
        CloudApiResult<CloudAccount> me = session.cloudApiClient().account();
        assertEquals(200, me.httpStatus());
        E2EContext.evidence("offline-recovery", "stateBeforeIn=OFFLINE_SESSION/SERVICE_UNAVAILABLE "
                + "stateAfterRecovery=AUTHENTICATED apiAfterRecovery=200");
    }

    @Test
    @Order(9)
    @DisplayName("两账号越权：B 携带自身有效设备会话访问 A 资源全部 403；抢注 409；审计记录越权；A 资源不变")
    void secondAccountCannotAccessFirstAccountResources() {
        CloudSessionManager sessionB = E2EContext.signIn(
                CloudSessionManager.configured(ctx.settings, ctx.tokenStoreB),
                E2EContext.USER_B, E2EContext.PASSWORD_B);
        ctx.sessionB = sessionB;
        assertEquals(CloudSessionState.AUTHENTICATED, sessionB.state());
        ctx.accountKeyB = sessionB.snapshot().accountKey();
        assertNotEquals(ctx.registrationA.accountKey(), ctx.accountKeyB, "两个真实账号 accountKey 必须不同");
        CloudApiClient apiB = sessionB.cloudApiClient();
        CloudApiResult<CloudAccount> meB = apiB.account();
        assertEquals(200, meB.httpStatus());
        ctx.cloudAccountIdB = meB.value().id();
        assertNotEquals(ctx.cloudAccountIdA, ctx.cloudAccountIdB);

        // B 先建立自己的有效工作区 + 设备会话：证明后续 403 是越权拒绝而非 B 会话缺失。
        cloudWorkspaceIdB = "e2e-ws-b-" + UUID.randomUUID();
        CloudApiResult<CloudWorkspace> createdB = apiB.registerWorkspace(cloudWorkspaceIdB,
                "E2E Workspace B", 20);
        assertTrue(createdB.isSuccess(), "B 登记自己的工作区必须成功");
        cloudWorkspaceIdB = createdB.value().id();
        deviceKeyB = UUID.randomUUID().toString();
        CloudApiResult<CloudDevice> deviceB = apiB.registerDevice(cloudWorkspaceIdB, deviceKeyB,
                "E2E Desktop B", PLATFORM);
        assertEquals(201, deviceB.httpStatus(), "B 登记自己的设备必须 201");
        CloudApiClient deviceApiB = apiB.withDeviceKey(deviceKeyB);
        assertEquals(200, deviceApiB.getWorkspace(cloudWorkspaceIdB).httpStatus(),
                "B 自己的设备会话必须可用");

        assertDenied(deviceApiB.getWorkspace(ctx.cloudWorkspaceIdA), 403, "B GET A workspace");
        assertDenied(deviceApiB.listDevices(ctx.cloudWorkspaceIdA), 403, "B GET A devices");
        assertDenied(deviceApiB.listEntitlements(ctx.cloudWorkspaceIdA), 403, "B GET A entitlements");
        assertDenied(deviceApiB.revokeDevice(ctx.cloudWorkspaceIdA, ctx.deviceIdA), 403,
                "B DELETE A device");
        assertDenied(deviceApiB.unbindWorkspace(ctx.cloudWorkspaceIdA), 403, "B DELETE A binding");
        CloudApiResult<CloudWorkspace> conflict = deviceApiB.registerWorkspace(ctx.clientWorkspaceIdA,
                "B claims A", 20);
        assertEquals(409, conflict.httpStatus(), "B 注册 A 的 clientWorkspaceId 必须冲突");
        assertFalse(conflict.isSuccess());

        // A 资源未被 B 改变（设备仍 ACTIVE，工作区仍可读）。
        CloudApiClient deviceApiA = ctx.sessionA.cloudApiClient().withDeviceKey(deviceKeyA);
        CloudApiResult<CloudWorkspace> stillA = deviceApiA.getWorkspace(ctx.cloudWorkspaceIdA);
        assertEquals(200, stillA.httpStatus());
        assertEquals(ctx.cloudWorkspaceIdA, stillA.value().id());
        assertEquals(200, deviceApiA.listDevices(ctx.cloudWorkspaceIdA).httpStatus());
        assertTrue(deviceApiA.listDevices(ctx.cloudWorkspaceIdA).value().stream()
                .anyMatch(device -> ctx.deviceIdA.equals(device.id()) && "ACTIVE".equals(device.state())),
                "B 的越权尝试不得撤销/改变 A 的设备");
        assertEquals(200, ctx.sessionA.cloudApiClient().account().httpStatus());

        // 服务端审计记录 B 的两层越权：设备会话拒绝 + 工作区归属拒绝 + 抢注拒绝。
        CloudApiClient.Lease leaseB = sessionB.acquire(false);
        E2EContext.RawResponse auditResponse = ctx.rawGet("/v1/accounts/me/audit?limit=100",
                leaseB.accessToken());
        assertEquals(200, auditResponse.status());
        Map<String, Object> auditPage = ctx.parseObject(auditResponse.body());
        assertTrue(Boolean.TRUE.equals(auditContains(auditPage, "device.session.check", "DENIED")),
                "审计必须记录 device.session.check DENIED");
        assertTrue(Boolean.TRUE.equals(auditContains(auditPage, "workspace.access", "DENIED")),
                "审计必须记录 workspace.access DENIED");
        assertTrue(Boolean.TRUE.equals(auditContains(auditPage, "workspace.register", "DENIED")),
                "审计必须记录 workspace.register DENIED");

        CloudApiResult<List<CloudAuditEvent>> clientAudit = deviceApiB.auditEvents(100, 0);
        E2EContext.evidence("cross-account", "getWorkspace=403 devices=403 entitlements=403 "
                + "deleteDevice=403 unbind=403 registerConflict=409 deviceSessionDenied=true "
                + "workspaceAccessDenied=true auditRegisterDenied=true A.deviceStillActive=true "
                + "clientAuditSuccess=" + clientAudit.isSuccess()
                + " clientAuditError=" + (clientAudit.error() == null ? "none" : clientAudit.error().code()));
    }

    @Test
    @Order(10)
    @DisplayName("账号切换隔离：TokenStore accountKey 不同、lease 不串、切换后 account/subject 不串、设备键不能替令牌提权")
    void accountSwitchIsolatesTokensAndIdentity() {
        CloudSessionManager sessionA = ctx.sessionA;
        CloudSessionManager sessionB = ctx.sessionB;
        String keyA = sessionA.snapshot().accountKey();
        String keyB = sessionB.snapshot().accountKey();
        assertNotEquals(keyA, keyB);
        CloudTokens tokensA = ctx.tokensOf(ctx.tokenStoreA, keyA);
        CloudTokens tokensB = ctx.tokensOf(ctx.tokenStoreB, keyB);
        assertFalse(tokensA.accessToken().equals(tokensB.accessToken()),
                "两个账号的 access token 不得相同");

        CloudApiClient.Lease leaseA = sessionA.acquire(false);
        CloudApiClient.Lease leaseB = sessionB.acquire(false);
        assertEquals(keyA, leaseA.accountKey());
        assertEquals(keyB, leaseB.accountKey());
        assertTrue(leaseA.accessToken().equals(tokensA.accessToken()),
                "A 的 lease 必须使用 A 的令牌");
        assertTrue(leaseB.accessToken().equals(tokensB.accessToken()),
                "B 的 lease 必须使用 B 的令牌");
        assertFalse(leaseA.accessToken().equals(leaseB.accessToken()));

        InMemoryTokenStore shared = new InMemoryTokenStore();
        shared.save(keyA, tokensA);
        shared.save(keyB, tokensB);
        CloudSessionManager switcher = CloudSessionManager.configured(ctx.settings, shared);
        switcher.restore(keyA);
        assertEquals(CloudSessionState.AUTHENTICATED, switcher.state());
        CloudApiResult<CloudAccount> asA = switcher.cloudApiClient().account();
        assertEquals(ctx.cloudAccountIdA, asA.value().id());
        assertEquals(200, switcher.cloudApiClient().withDeviceKey(deviceKeyA)
                .getWorkspace(ctx.cloudWorkspaceIdA).httpStatus());
        switcher.restore(keyB);
        assertEquals(CloudSessionState.AUTHENTICATED, switcher.state());
        assertEquals(keyB, switcher.snapshot().accountKey(), "切换后 accountKey 必须是 B");
        assertNotEquals(keyA, switcher.snapshot().accountKey());
        CloudApiResult<CloudAccount> asB = switcher.cloudApiClient().account();
        assertEquals(ctx.cloudAccountIdB, asB.value().id(), "切换后不得用 A 的令牌访问 B 的账号");
        assertEquals(403, switcher.cloudApiClient().withDeviceKey(deviceKeyA)
                .getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(),
                "B 的令牌 + A 的 deviceKey 不得访问 A 的工作区");
        switcher.restore(keyA);
        assertEquals(ctx.cloudAccountIdA, switcher.cloudApiClient().account().value().id());
        E2EContext.evidence("account-switch", "accountKeyDistinct=true leaseAccountKeyIsolated=true "
                + "switchAtoBAccountIdentitiesDistinct=true foreignDeviceKey=403 switchBackA=true");
    }

    @Test
    @Order(11)
    @DisplayName("账号切换 + 本地双工作区：A/B 训练/照片/Agent 记忆/提案/草稿隔离，云绑定归属正确、令牌与设备键不串")
    void accountSwitchKeepsLocalWorkspacesIsolated(@TempDir Path tempDir) {
        try (LocalWorkspaceFixture fixture = LocalWorkspaceFixture.create(tempDir)) {
            fixture.activate(fixture.workspaceA);
            assertNotNull(fixture.readTraining("A"), "工作区 A 必须读到自己的训练会话");
            assertNull(fixture.readTraining("B"), "B 的训练不得出现在 A");
            assertEquals("photo-A", fixture.readPhoto("A"));
            assertEquals("记忆-A", fixture.readMemory("A"));
            assertEquals("ADD_SET", fixture.readProposalKind("A"));
            assertTrue(fixture.readDraftTag("A").contains("A"));
            assertTrue(fixture.databasePath().toAbsolutePath().normalize()
                            .startsWith(fixture.workspaceA.directory().toAbsolutePath().normalize()),
                    "业务库必须位于工作区 A 目录");
            assertTrue(fixture.photoFileExists("A"));
            assertFalse(java.nio.file.Files.isRegularFile(fixture.workspaceA.directory()
                    .resolve("photos").resolve("vault").resolve("photo-B.fapv")),
                    "B 的照片不得写进工作区 A 目录");
            assertNull(fixture.readMemory("B"));

            fixture.activate(fixture.workspaceB);
            assertNotNull(fixture.readTraining("B"), "工作区 B 必须读到自己的训练会话");
            assertNull(fixture.readTraining("A"), "A 的训练不得出现在 B");
            assertEquals("photo-B", fixture.readPhoto("B"));
            assertEquals("记忆-B", fixture.readMemory("B"));
            assertEquals("REMOVE_SET", fixture.readProposalKind("B"));
            assertTrue(fixture.readDraftTag("B").contains("B"));
            assertNull(fixture.readDraftTag("A"));
            assertTrue(fixture.photoFileExists("B"));
            assertFalse(java.nio.file.Files.isRegularFile(fixture.workspaceB.directory()
                    .resolve("photos").resolve("vault").resolve("photo-A.fapv")),
                    "A 的照片不得写进工作区 B 目录");
            assertTrue(fixture.databasePath().toAbsolutePath().normalize()
                            .startsWith(fixture.workspaceB.directory().toAbsolutePath().normalize()),
                    "业务库必须位于工作区 B 目录");

            // A/B 本地工作区分别由账号 A/B 绑定云端工作区，并各自登记自己的设备会话。
            CloudApiClient apiA = ctx.sessionA.cloudApiClient();
            CloudApiClient apiB = ctx.sessionB.cloudApiClient();
            String clientA = "e2e-local-a-" + fixture.workspaceA.id();
            String clientB = "e2e-local-b-" + fixture.workspaceB.id();
            CloudApiResult<CloudWorkspace> cloudA = apiA.registerWorkspace(clientA, "本地工作区 A", 20);
            CloudApiResult<CloudWorkspace> cloudB = apiB.registerWorkspace(clientB, "本地工作区 B", 20);
            assertTrue(cloudA.isSuccess(), "A 账号必须能绑定本地工作区 A");
            assertTrue(cloudB.isSuccess(), "B 账号必须能绑定本地工作区 B");
            assertNotEquals(cloudA.value().id(), cloudB.value().id());
            // 同一稳定 deviceKey 可绑定账号下的多个工作区；但一个 Keycloak 登录会话（sid）
            // 只能绑定一个 deviceKey（fa_idp_session_guard 金标），因此这里复用主设备键。
            CloudApiResult<CloudDevice> localA = apiA.registerDevice(cloudA.value().id(), deviceKeyA,
                    "E2E 本地工作区 A", PLATFORM);
            CloudApiResult<CloudDevice> localB = apiB.registerDevice(cloudB.value().id(), deviceKeyB,
                    "E2E 本地工作区 B", PLATFORM);
            assertEquals(201, localA.httpStatus(), "A 账号必须能把稳定设备绑定到本地工作区 A");
            assertEquals(201, localB.httpStatus(), "B 账号必须能把稳定设备绑定到本地工作区 B");
            assertEquals(deviceKeyA, localA.value().deviceKey(), "绑定后仍必须回显同一稳定 deviceKey");
            assertEquals(deviceKeyB, localB.value().deviceKey(), "绑定后仍必须回显同一稳定 deviceKey");
            CloudApiClient deviceLocalA = apiA.withDeviceKey(deviceKeyA);
            CloudApiClient deviceLocalB = apiB.withDeviceKey(deviceKeyB);
            assertEquals(200, deviceLocalA.getWorkspace(cloudA.value().id()).httpStatus());
            assertEquals(403, deviceLocalB.getWorkspace(cloudA.value().id()).httpStatus());
            assertEquals(403, deviceLocalA.getWorkspace(cloudB.value().id()).httpStatus());
            assertEquals(200, deviceLocalB.getWorkspace(cloudB.value().id()).httpStatus());

            // 切换本地工作区不改变云会话账号；A 的令牌/设备键不得用于 B 的请求。
            String keyABefore = ctx.sessionA.snapshot().accountKey();
            String keyBBefore = ctx.sessionB.snapshot().accountKey();
            fixture.activate(fixture.workspaceB);
            assertEquals(keyABefore, ctx.sessionA.snapshot().accountKey());
            assertEquals(keyBBefore, ctx.sessionB.snapshot().accountKey());
            CloudApiClient.Lease leaseA = ctx.sessionA.acquire(false);
            CloudApiClient.Lease leaseB = ctx.sessionB.acquire(false);
            assertEquals(keyABefore, leaseA.accountKey());
            assertEquals(keyBBefore, leaseB.accountKey());
            assertFalse(leaseA.accessToken().equals(leaseB.accessToken()),
                    "A/B 请求必须使用各自账号的令牌");
            assertEquals(ctx.cloudAccountIdA, ctx.sessionA.cloudApiClient().account().value().id());
            assertEquals(ctx.cloudAccountIdB, ctx.sessionB.cloudApiClient().account().value().id());
            assertEquals(200, deviceLocalA.getWorkspace(cloudA.value().id()).httpStatus());
            assertEquals(403, deviceLocalA.getWorkspace(cloudB.value().id()).httpStatus());

            fixture.activate(fixture.workspaceA);
            assertNotNull(fixture.readTraining("A"));
            assertNull(fixture.readTraining("B"));
            E2EContext.evidence("account-switch+local-workspaces",
                    "trainingIsolated=true photoIsolated=true agentMemoryIsolated=true "
                            + "proposalIsolated=true draftIsolated=true cloudBindingsDistinct=true "
                            + "crossAccountWorkspaceStatus=403 tokenStoreKeysDistinct=true "
                            + "deviceSessionsBoundPerWorkspace=true");
        }
    }

    @Test
    @Order(12)
    @DisplayName("登出独立设备会话：end-session/revocation 成功、本地令牌删除、服务端旧会话 403、主设备会话仍可用")
    void logoutWithIndependentDeviceSessionInvalidatesOnlyThatSession() {
        InMemoryTokenStore storeA3 = new InMemoryTokenStore();
        CloudSessionManager sessionA3 = E2EContext.signIn(
                CloudSessionManager.configured(ctx.settings, storeA3),
                ctx.emailA, ctx.passwordAUpdated);
        assertEquals(CloudSessionState.AUTHENTICATED, sessionA3.state());
        String accountKeyA3 = sessionA3.snapshot().accountKey();
        CloudTokens tokensA3 = ctx.tokensOf(storeA3, accountKeyA3);
        String accessA3 = tokensA3.accessToken();
        String deviceKeyA3 = UUID.randomUUID().toString();
        CloudApiClient apiA3 = sessionA3.cloudApiClient();
        CloudApiResult<CloudDevice> registered = apiA3.registerDevice(ctx.cloudWorkspaceIdA,
                deviceKeyA3, "E2E 登出设备 A3", PLATFORM);
        assertEquals(201, registered.httpStatus(), "登出测试的独立设备会话必须登记成功");
        CloudApiClient deviceApiA3 = apiA3.withDeviceKey(deviceKeyA3);
        assertEquals(200, deviceApiA3.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus());

        URI endSession = ctx.oidc.endSessionUri(tokensA3.idToken());
        assertNotNull(endSession, "Keycloak 必须提供 end_session 端点");
        int endSessionStatus = getWithoutRedirect(endSession);
        assertTrue(endSessionStatus == 302 || endSessionStatus == 303 || endSessionStatus == 200,
                "end-session 必须成功（实际 HTTP " + endSessionStatus + "）");

        SignOutResult signOut = sessionA3.signOut();
        assertTrue(signOut.tokensDeleted(), "登出必须删除本地令牌");
        assertTrue(signOut.revoked(), "登出必须调用真实 Keycloak revocation 端点");
        assertTrue(storeA3.load(accountKeyA3).isEmpty(), "TokenStore 中不得残留令牌");
        assertEquals(CloudSessionState.LOCAL, sessionA3.state());
        assertNull(sessionA3.snapshot().lastErrorCode(), "成功登出后不应残留错误码");

        CloudApiResult<CloudAccount> afterLogout = sessionA3.cloudApiClient().account();
        assertTrue(afterLogout.isFailure());
        assertEquals(CloudApiErrorCode.UNAUTHORIZED, afterLogout.error().code(),
                "登出后 CloudApiClient 必须返回 UNAUTHORIZED/EXPIRED，而不是 200");
        CloudAuthErrorCode acquireError = null;
        try {
            sessionA3.acquire(false);
        } catch (CloudAuthException e) {
            acquireError = e.code();
        }
        assertEquals(CloudAuthErrorCode.NOT_AUTHENTICATED, acquireError,
                "登出后 acquire 必须报告未认证");

        // 登出会写 sid 墓碑：旧 access token + 设备键立即 403；其它设备会话不受影响。
        CloudHttp.Response oldSession = cloudHttp.get(CLOUD,
                "/v1/workspaces/" + ctx.cloudWorkspaceIdA, accessA3, deviceKeyA3);
        assertEquals(403, oldSession.status(), "登出后旧设备会话必须失效（device_not_active）");
        assertTrue(oldSession.body().contains("device_not_active"),
                "旧会话拒绝原因必须是 device_not_active");
        assertEquals(CloudSessionState.AUTHENTICATED, ctx.sessionA.state(),
                "其它设备的登出不得改变主会话状态");
        assertEquals(200, ctx.sessionA.cloudApiClient().withDeviceKey(deviceKeyA)
                .getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(), "主设备会话必须仍可用");

        E2EContext.RawResponse invalidToken = ctx.rawGet("/v1/accounts/me", "invalid.jwt.token");
        assertEquals(401, invalidToken.status(), "无效令牌访问 Cloud Server 必须 401");
        E2EContext.evidence("logout", "endSessionStatus=" + endSessionStatus
                + " tokensDeleted=true revocation=true postLogoutClient=UNAUTHORIZED "
                + "oldDeviceSessionHttp=403/device_not_active mainDeviceSessionHttp=200 "
                + "invalidTokenHttp=401");
    }

    @Test
    @Order(13)
    @DisplayName("owner 解绑→404→重绑→旧设备会话失效；重新登录登记同一稳定 deviceKey 后恢复访问")
    void ownerUnbindRebindRequiresFreshDeviceSession() {
        CloudApiClient deviceApiA = ctx.sessionA.cloudApiClient().withDeviceKey(deviceKeyA);
        assertEquals(200, deviceApiA.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus());

        assertEquals(204, deviceApiA.unbindWorkspace(ctx.cloudWorkspaceIdA).httpStatus(),
                "owner 解绑必须 204");
        assertEquals(404, deviceApiA.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(),
                "解绑后工作区绑定必须 404（不得以设备错误掩盖解绑结果）");

        CloudApiResult<CloudWorkspace> rebound = ctx.sessionA.cloudApiClient()
                .registerWorkspace(ctx.clientWorkspaceIdA, "E2E Workspace A", 20);
        assertTrue(rebound.isSuccess(), "owner 解绑后必须可重新绑定同一 clientWorkspaceId");
        assertEquals(200, rebound.httpStatus());
        assertEquals(ctx.cloudWorkspaceIdA, rebound.value().id());

        assertEquals(403, deviceApiA.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(),
                "解绑会撤销该工作区的设备会话；重绑后旧设备会话必须仍然 403");

        InMemoryTokenStore storeA4 = new InMemoryTokenStore();
        CloudSessionManager sessionA4 = E2EContext.signIn(
                CloudSessionManager.configured(ctx.settings, storeA4),
                ctx.emailA, ctx.passwordAUpdated);
        assertEquals(CloudSessionState.AUTHENTICATED, sessionA4.state());
        CloudApiClient apiA4 = sessionA4.cloudApiClient();
        CloudApiResult<CloudDevice> reRegistered = apiA4.registerDevice(ctx.cloudWorkspaceIdA,
                deviceKeyA, "E2E Desktop A", PLATFORM);
        assertEquals(201, reRegistered.httpStatus(), "新登录必须能重新登记同一稳定 deviceKey");
        assertEquals(ctx.deviceIdA, reRegistered.value().id(), "稳定 deviceKey 必须映射到同一设备 id");
        assertEquals("ACTIVE", reRegistered.value().state(), "重新登记后设备必须恢复 ACTIVE");
        CloudApiClient deviceApiA4 = apiA4.withDeviceKey(deviceKeyA);
        assertEquals(200, deviceApiA4.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus(),
                "重新登录并登记设备后工作区必须可读");
        assertEquals(200, deviceApiA4.listDevices(ctx.cloudWorkspaceIdA).httpStatus());

        // 工作区解绑只影响设备/工作区，不影响账号级 API；旧设备会话仍是 403。
        assertEquals(200, ctx.sessionA.cloudApiClient().account().httpStatus());
        assertEquals(403, deviceApiA.getWorkspace(ctx.cloudWorkspaceIdA).httpStatus());
        E2EContext.evidence("unbind-rebind", "unbind=204 getAfterUnbind=404 rebindStatus=200 "
                + "oldDeviceSession=403 freshLogin=ok reRegisterDevice=201 sameStableDeviceId=true "
                + "getAfterReRegister=200 accountLevel=200");
    }

    private static int getWithoutRedirect(URI uri) {
        try {
            HttpResponse<String> response = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build()
                    .send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
            return response.statusCode();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("end-session 请求失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("end-session 请求被中断", e);
        }
    }

    private static void assertDenied(CloudApiResult<?> result, int expectedStatus, String what) {
        assertFalse(result.isSuccess(), what + " 不得成功");
        assertEquals(expectedStatus, result.httpStatus(), what + " 必须返回 HTTP " + expectedStatus);
    }

    private static String stateOf(List<CloudDevice> devices, String id) {
        if (devices == null) {
            return null;
        }
        return devices.stream().filter(device -> id.equals(device.id())).map(CloudDevice::state)
                .findFirst().orElse(null);
    }

    @SuppressWarnings("unchecked")
    private static Boolean auditContains(Map<String, Object> page, String action, String outcome) {
        Object items = page.get("items");
        if (!(items instanceof List<?> list)) {
            return false;
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> row = (Map<String, Object>) map;
                if (action.equals(String.valueOf(row.get("action")))
                        && outcome.equals(String.valueOf(row.get("outcome")))) {
                    return true;
                }
            }
        }
        return false;
    }
}

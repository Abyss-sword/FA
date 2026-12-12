package e2e;

import application.cloud.api.CloudAccount;
import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiResult;
import application.cloud.api.CloudDevice;
import application.cloud.api.CloudEntitlement;
import application.cloud.api.CloudWorkspace;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.JwtVerifier;
import application.cloud.oidc.OidcAuthorization;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import cloud.support.ScriptedBrowser;
import e2e.support.MailHogMailbox;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 3.4-B 最小真实端到端冒烟：真实 Keycloak 注册+MailHog 邮箱验证+PKCE 登录，
 * 然后使用真实 access token 调用 Cloud Server 的账号/工作区/设备/权益接口。
 *
 * <p>只输出布尔/状态/HTTP 状态，不输出令牌、密码、验证链接、完整邮箱或 subject。</p>
 */
public final class E2ESmokeMain {

    public static void main(String[] args) throws Exception {
        if (!"1".equals(System.getenv("FA_E2E"))) {
            System.out.println("SKIP: FA_E2E != 1");
            return;
        }
        OidcSettings settings = OidcSettings.fromEnvironment();
        URI mailhog = URI.create(env("FA_MAILHOG_URL", "http://127.0.0.1:8025"));
        long stamp = Instant.now().getEpochSecond();
        String email = "fa.e2e.smoke." + stamp + "@fitnessanalyzer.example";
        String password = "FaE2e!" + stamp;
        String maskedEmail = email.replaceAll("^(fa\\.e2e\\.smoke\\.[0-9]{4}).*?(@.*)$", "$1***$2");

        System.out.println("STEP 1 real Keycloak discovery: issuer=" + settings.issuer());
        OidcClient oidc = new OidcClient(settings);
        System.out.println("STEP 1 result: metadataReachable=" + (oidc.metadata() != null)
                + " loopbackPort=" + settings.redirectUri().getPort());

        System.out.println("STEP 2 register new account via browser + verify email via MailHog");
        MailHogMailbox mailbox = new MailHogMailbox(mailhog);
        ScriptedBrowser browser = new ScriptedBrowser(email, password, email, "E2E", "Smoke");
        AuthorizationResult result;
        OidcAuthorization authorization = startAuthorizationWithRetry(oidc);
        try (OidcAuthorization opened = authorization) {
            opened.openInBrowser(uri -> browser.register(uri));
            result = opened.awaitResult();
        }
        JwtVerifier.VerifiedJwt access = oidc.verifyAccessToken(result.tokens().accessToken());
        System.out.println("STEP 2 result: issuerMatch="
                + settings.issuer().toString().equals(result.issuer())
                + " accessAudContainsCloud=" + access.audience().contains(settings.cloudApiAudience())
                + " azpMatch=" + settings.clientId().equals(access.authorizedParty())
                + " emailVerified=" + email.equals(result.email())
                + " accountKeyLen=" + result.accountKey().length()
                + " mailhogMessages=" + mailbox.countFor(email));

        System.out.println("STEP 3 call Cloud Server with real token: " + settings.cloudApiBaseUri());
        CloudApiClient api = new CloudApiClient(settings.cloudApiRoot(),
                forceRefresh -> new CloudApiClient.Lease(result.accountKey(),
                        result.tokens().accessToken(), result.tokens().expiresAtEpochSeconds()));
        CloudApiResult<CloudAccount> me = api.account();
        System.out.println("STEP 3 accounts/me: success=" + me.isSuccess() + " status=" + me.httpStatus());
        if (me.isSuccess()) {
            System.out.println("STEP 3 accountIdPresent=" + (me.value().id() != null && !me.value().id().isBlank())
                    + " statusField=" + me.value().status());
        }
        CloudApiResult<CloudAccount> patched = api.updateDisplayName("E2E Smoke " + stamp);
        System.out.println("STEP 3 PATCH displayName: success=" + patched.isSuccess()
                + " status=" + patched.httpStatus());

        String clientWorkspaceId = "e2e-smoke-" + UUID.randomUUID();
        CloudApiResult<CloudWorkspace> created = api.registerWorkspace(clientWorkspaceId,
                "E2E Smoke Workspace", 20);
        System.out.println("STEP 4 POST workspace: success=" + created.isSuccess()
                + " status=" + created.httpStatus());
        String workspaceId = created.isSuccess() && created.value() != null ? created.value().id() : null;
        CloudApiResult<CloudWorkspace> repeated = api.registerWorkspace(clientWorkspaceId,
                "E2E Smoke Workspace", 20);
        System.out.println("STEP 4 repeat idempotent: success=" + repeated.isSuccess()
                + " status=" + repeated.httpStatus()
                + " sameId=" + (repeated.isSuccess() && repeated.value() != null
                && workspaceId != null && workspaceId.equals(repeated.value().id())));
        if (workspaceId != null) {
            CloudApiResult<CloudWorkspace> fetched = api.getWorkspace(workspaceId);
            System.out.println("STEP 4 GET workspace: success=" + fetched.isSuccess()
                    + " status=" + fetched.httpStatus());
            CloudApiResult<CloudDevice> device = api.registerDevice(workspaceId, "E2E Smoke PC", "WINDOWS");
            System.out.println("STEP 5 register device: success=" + device.isSuccess()
                    + " status=" + device.httpStatus());
            String deviceId = device.isSuccess() && device.value() != null ? device.value().id() : null;
            CloudApiResult<List<CloudDevice>> devices = api.listDevices(workspaceId);
            System.out.println("STEP 5 list devices: success=" + devices.isSuccess()
                    + " status=" + devices.httpStatus()
                    + " count=" + (devices.isSuccess() && devices.value() != null ? devices.value().size() : -1));
            if (deviceId != null) {
                CloudApiResult<Void> revoked = api.revokeDevice(workspaceId, deviceId);
                System.out.println("STEP 5 revoke device: success=" + revoked.isSuccess()
                        + " status=" + revoked.httpStatus());
                CloudApiResult<List<CloudDevice>> after = api.listDevices(workspaceId);
                String state = "";
                if (after.isSuccess() && after.value() != null) {
                    for (CloudDevice d : after.value()) {
                        if (deviceId.equals(d.id())) {
                            state = d.state();
                        }
                    }
                }
                System.out.println("STEP 5 device state after revoke=" + state);
            }
            CloudApiResult<List<CloudEntitlement>> entitlements = api.listEntitlements(workspaceId);
            System.out.println("STEP 6 entitlements: success=" + entitlements.isSuccess()
                    + " status=" + entitlements.httpStatus()
                    + " count=" + (entitlements.isSuccess() && entitlements.value() != null
                    ? entitlements.value().size() : -1));
        }
        System.out.println("HTTP direct /health status=" + direct(settings.cloudApiRoot() + "/health", null));
        System.out.println("SMOKE_OK account=" + maskedEmail + " workspacePresent=" + (workspaceId != null));
    }

    /** Windows 上 loopback 端口关闭后可能短暂 TIME_WAIT；重试直到可绑定。 */
    private static OidcAuthorization startAuthorizationWithRetry(OidcClient oidc) throws Exception {
        application.cloud.oidc.CloudAuthException last = null;
        for (int attempt = 0; attempt < 90; attempt++) {
            try {
                return oidc.startAuthorization();
            } catch (application.cloud.oidc.CloudAuthException e) {
                last = e;
                if (e.code() != application.cloud.oidc.CloudAuthErrorCode.PORT_UNAVAILABLE) {
                    throw e;
                }
                Thread.sleep(1000L);
            }
        }
        throw last;
    }

    private static int direct(String url, String bearer) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).GET();
        if (bearer != null) {
            builder.header("Authorization", "Bearer " + bearer);
        }
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return response.statusCode();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}

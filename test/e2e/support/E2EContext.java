package e2e.support;

import application.cloud.CloudTokens;
import application.cloud.api.CloudApiClient;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.BrowserLauncher;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;
import application.cloud.oidc.OidcAuthorization;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudSessionManager;
import cloud.support.InMemoryTokenStore;
import cloud.support.ScriptedBrowser;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 3.4-B E2E 共享上下文：真实 Keycloak / MailHog / Cloud Server 配置与一次运行内的账号/工作区状态。
 *
 * <p>所有敏感值（密码、令牌、验证链接、subject）只保存在内存；证据输出只允许布尔/状态/HTTP 状态。
 * 禁止 mock IdP：所有令牌都由本机真实 Keycloak 通过授权码+PKCE 或真实密码登录签发。</p>
 */
public final class E2EContext {

    public static final String ISSUER = env("FA_OIDC_ISSUER_URI",
            "http://127.0.0.1:8180/realms/fitnessanalyzer");
    public static final URI MAILHOG = URI.create(env("FA_MAILHOG_URL", "http://127.0.0.1:8025"));
    public static final URI CLOUD_API = URI.create(env("FA_CLOUD_API_BASE_URI", "http://127.0.0.1:8081"));
    public static final String CLOUD_AUDIENCE = env("FA_CLOUD_API_AUDIENCE", "fitnessanalyzer-cloud-api");
    public static final String USER_B = env("FA_E2E_USER_B", "fa.test.b@fitnessanalyzer.example");
    public static final String PASSWORD_B = env("FA_E2E_PASSWORD_B", "FaTestB!2345");

    private static E2EContext instance;

    public final OidcSettings settings;
    public final OidcClient oidc;
    public final MailHogMailbox mailbox;
    public final String stamp;
    public final String emailA;
    public final String passwordA;
    public final String passwordAUpdated;
    public final InMemoryTokenStore tokenStoreA = new InMemoryTokenStore();
    public final InMemoryTokenStore tokenStoreB = new InMemoryTokenStore();

    public AuthorizationResult registrationA;
    public CloudSessionManager sessionA;
    public CloudSessionManager sessionB;
    public String cloudAccountIdA;
    public String cloudAccountIdB;
    public String clientWorkspaceIdA;
    public String cloudWorkspaceIdA;
    public String deviceIdA;
    public String accountKeyB;
    public String displayNameA;

    private E2EContext() {
        this.settings = OidcSettings.fromEnvironment();
        this.oidc = new OidcClient(settings);
        this.mailbox = new MailHogMailbox(MAILHOG);
        this.stamp = Long.toString(Instant.now().getEpochSecond());
        this.emailA = "fa.e2e.a." + stamp + "@fitnessanalyzer.example";
        this.passwordA = "FaE2e!" + stamp;
        this.passwordAUpdated = "FaE2eUpdated!" + stamp;
    }

    public static synchronized E2EContext get() {
        if (instance == null) {
            instance = new E2EContext();
        }
        return instance;
    }

    /** 仅用于本地双工作区隔离测试：不依赖云端账号。 */
    public static String maskedEmail(String email) {
        int at = email.indexOf('@');
        if (at <= 4) {
            return "***" + email.substring(Math.max(0, at));
        }
        return email.substring(0, 4) + "***" + email.substring(at);
    }

    public static <T> T retryPortUnavailable(Supplier<T> action) {
        CloudAuthException last = null;
        for (int attempt = 0; attempt < 90; attempt++) {
            try {
                return action.get();
            } catch (CloudAuthException e) {
                last = e;
                if (e.code() != CloudAuthErrorCode.PORT_UNAVAILABLE) {
                    throw e;
                }
                sleep(1000L);
            }
        }
        throw last == null ? new IllegalStateException("授权端口不可用") : last;
    }

    /** 真实注册：Keycloak 注册页 -> MailHog 验证邮件 -> 邮箱验证/必填密码动作 -> PKCE 登录。 */
    public AuthorizationResult registerAccountA() {
        if (registrationA != null) {
            return registrationA;
        }
        registrationA = retryPortUnavailable(() -> {
            ScriptedBrowser browser = new ScriptedBrowser(emailA, passwordA, emailA, "E2E", "AccountA");
            try (OidcAuthorization authorization = oidc.startAuthorization()) {
                authorization.openInBrowser(uri -> browser.register(uri));
                return authorization.awaitResult();
            }
        });
        return registrationA;
    }

    /** 已有账号真实登录（浏览器表单）。 */
    public static CloudSessionManager signIn(CloudSessionManager session, String email, String password) {
        return retryPortUnavailable(() -> {
            ScriptedBrowser browser = new ScriptedBrowser(email, password);
            session.signIn(uri -> browser.login(uri));
            return session;
        });
    }

    public CloudApiClient apiClient(CloudSessionManager session) {
        return session.cloudApiClient();
    }

    public CloudTokens tokensOf(InMemoryTokenStore store, String accountKey) {
        return store.load(accountKey)
                .orElseThrow(() -> new IllegalStateException("TokenStore 中没有该账号的令牌"));
    }

    /** 密码授权端点真实探测（仅本地测试开启 direct grant），返回 HTTP 状态码；不记录密码。 */
    public int passwordGrantStatus(String username, String password) {
        String form = "grant_type=password&client_id=" + enc(settings.clientId())
                + "&username=" + enc(username) + "&password=" + enc(password)
                + "&scope=" + enc("openid profile email");
        try {
            HttpResponse<String> response = http().send(HttpRequest.newBuilder(
                            URI.create(settings.issuer() + "/protocol/openid-connect/token"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return response.statusCode();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法访问 Keycloak token 端点", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("访问 Keycloak token 端点被中断", e);
        }
    }

    /** 原始 HTTP GET，用于审计/401 等需要直接 HTTP 状态的断言；令牌只在本机内存。 */
    public RawResponse rawGet(String path, String bearer) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(CLOUD_API + path))
                    .timeout(Duration.ofSeconds(15)).header("Accept", "application/json").GET();
            if (bearer != null) {
                builder.header("Authorization", "Bearer " + bearer);
            }
            HttpResponse<String> response = http().send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new RawResponse(response.statusCode(), response.body());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法访问 Cloud Server", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("访问 Cloud Server 被中断", e);
        }
    }

    public Map<String, Object> parseObject(String json) {
        return util.SimpleJson.asObject(util.SimpleJson.parse(json));
    }

    public java.util.List<Map<String, Object>> parseObjectList(String json) {
        java.util.List<Map<String, Object>> result = new java.util.ArrayList<>();
        for (Object item : util.SimpleJson.asArray(util.SimpleJson.parse(json))) {
            result.add(util.SimpleJson.asObject(item));
        }
        return result;
    }

    public record RawResponse(int status, String body) {
    }

    /** 证据行格式（不含敏感值）。 */
    public static void evidence(String step, String detail) {
        System.out.println("[E2E] " + step + " | " + detail);
    }

    private static HttpClient http() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("重试等待被中断", e);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    public static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    public static BrowserLauncher browserFor(String email, String password) {
        return uri -> new ScriptedBrowser(email, password).login(uri);
    }
}

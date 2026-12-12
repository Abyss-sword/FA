package cloud.support;

import application.cloud.oidc.BrowserLauncher;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.OidcAuthorizationException;
import application.cloud.oidc.OidcSettings;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** OIDC 测试公共配置/浏览器实现。 */
public final class OidcTestFixtures {

    private OidcTestFixtures() {
    }

    public static OidcSettings settingsFor(FakeIdpServer idp) {
        return settingsFor(idp, FreePorts.freePort());
    }

    public static OidcSettings settingsFor(FakeIdpServer idp, int redirectPort) {
        return new OidcSettings(
                idp.issuerUri(),
                "fitnessanalyzer-desktop",
                URI.create("http://127.0.0.1:" + redirectPort + "/callback"),
                URI.create("http://127.0.0.1:" + redirectPort + "/logout"),
                List.of("openid", "profile", "email"),
                URI.create("http://127.0.0.1:8081"),
                "fitnessanalyzer-cloud-api",
                Duration.ofSeconds(3),
                Duration.ofSeconds(8),
                2,
                Duration.ofMinutes(5));
    }

    /**
     * 自动同意假 IdP 的浏览器：真实 GET authorize，跟随 302 到 loopback callback。
     * 与 OidcAuthorization 的 loopback 服务器形成完整链路。
     */
    public static BrowserLauncher autoApproveBrowser() {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .build();
        return uri -> {
            try {
                HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    throw new OidcAuthorizationException(CloudAuthErrorCode.AUTHORIZATION_DENIED,
                            "假浏览器收到 HTTP " + response.statusCode());
                }
            } catch (IOException e) {
                throw new OidcAuthorizationException(CloudAuthErrorCode.NETWORK,
                        "假浏览器访问授权端点失败");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new OidcAuthorizationException(CloudAuthErrorCode.CANCELLED, "假浏览器被中断");
            }
        };
    }

    /** 只丢弃请求的浏览器（用于超时/取消测试）。 */
    public static BrowserLauncher noopBrowser() {
        return uri -> { };
    }
}

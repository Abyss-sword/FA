package application.cloud.oidc;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** 公共 HTTP 辅助：有限重试、UTF-8 JSON 读取、错误分类。 */
final class OidcHttpSupport {

    private OidcHttpSupport() {
    }

    /**
     * GET 一个 JSON 文档。仅对网络错误、429、5xx 做有限重试；返回最后一次响应（可能仍是 5xx），
     * 网络错误在重试耗尽后抛 {@link OidcNetworkException}。
     */
    static HttpResponse<String> getJson(HttpClient client, URI uri, Duration timeout, int maxAttempts) {
        int attempts = Math.max(1, maxAttempts);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            try {
                HttpResponse<String> response = client.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = response.statusCode();
                if (status != 429 && status < 500) {
                    return response;
                }
                if (attempt == attempts) {
                    return response;
                }
            } catch (IOException e) {
                if (attempt == attempts) {
                    throw new OidcNetworkException("无法连接 OIDC 端点（" + safeHost(uri) + "）", e);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new OidcCancelledException("OIDC 网络请求被中断");
            }
            sleepBackoff(attempt);
        }
        throw new OidcNetworkException("无法连接 OIDC 端点（" + safeHost(uri) + "）");
    }

    /** POST application/x-www-form-urlencoded（token/revocation 端点，不做自动重试）。 */
    static HttpResponse<String> postForm(HttpClient client, URI uri, String form, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new OidcNetworkException("无法连接 token 端点（" + safeHost(uri) + "）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OidcCancelledException("token 请求被中断");
        }
    }

    private static void sleepBackoff(int attempt) {
        try {
            Thread.sleep(100L * Math.max(1, attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OidcCancelledException("OIDC 网络请求被中断");
        }
    }

    private static String safeHost(URI uri) {
        return uri.getHost() == null ? "unknown" : uri.getHost();
    }
}

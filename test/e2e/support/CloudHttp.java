package e2e.support;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import util.SimpleJson;

/**
 * 3.4-C 原始 HTTP 客户端：用真实 Keycloak 令牌 + 新设备头（X-Device-Key）验证 Cloud Server。
 *
 * <p>只在本机内存保存 Bearer/refresh token，不打印令牌/响应体；错误断言只看 HTTP 状态与
 * 稳定错误码。桌面端 CloudApiClient 的 X-Device-Key 接线由集成方负责，E2E 这里按服务端
 * 契约直接带原始头，避免测试依赖尚未接线的客户端。</p>
 */
public final class CloudHttp {

    public record Response(int status, String body, Map<String, List<String>> headers) {

        public String header(String name) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)
                        && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    return entry.getValue().get(0);
                }
            }
            return null;
        }

        public Map<String, Object> jsonObject() {
            return SimpleJson.asObject(SimpleJson.parse(body));
        }

        public List<Object> jsonArray() {
            return SimpleJson.asArray(SimpleJson.parse(body));
        }
    }

    public record Refreshed(int status, String accessToken, String refreshToken, String errorCode) {
    }

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public Response get(String base, String path, String bearer, String deviceKey) {
        return send("GET", URI.create(base + path), bearer, deviceKey, null);
    }

    public Response post(String base, String path, String bearer, String deviceKey, String json) {
        return send("POST", URI.create(base + path), bearer, deviceKey, json);
    }

    public Response patch(String base, String path, String bearer, String deviceKey, String json) {
        return send("PATCH", URI.create(base + path), bearer, deviceKey, json);
    }

    public Response delete(String base, String path, String bearer, String deviceKey) {
        return send("DELETE", URI.create(base + path), bearer, deviceKey, null);
    }

    public Response send(String method, URI uri, String bearer, String deviceKey, String json) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json");
        if (bearer != null && !bearer.isBlank()) {
            builder.header("Authorization", "Bearer " + bearer);
        }
        if (deviceKey != null && !deviceKey.isBlank()) {
            builder.header("X-Device-Key", deviceKey);
        }
        HttpRequest.BodyPublisher publisher = json == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8);
        if (json != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, publisher);
        try {
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Response(response.statusCode(), response.body(), response.headers().map());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法访问 Cloud Server", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("访问 Cloud Server 被中断", e);
        }
    }

    /**
     * 真实 Keycloak refresh_token 授权；用于断言撤销后 invalid_grant（HTTP 400）。
     * 成功时返回轮换后的 access/refresh token（只在内存）。
     */
    public Refreshed refresh(URI issuer, String clientId, String refreshToken) {
        String form = "grant_type=refresh_token&client_id=" + encode(clientId)
                + "&refresh_token=" + encode(refreshToken);
        HttpRequest request = HttpRequest.newBuilder(URI.create(issuer + "/protocol/openid-connect/token"))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 200) {
                Map<String, Object> json = SimpleJson.asObject(SimpleJson.parse(response.body()));
                return new Refreshed(200, SimpleJson.string(json, "access_token"),
                        SimpleJson.string(json, "refresh_token"), null);
            }
            String error = "";
            try {
                error = SimpleJson.string(SimpleJson.asObject(SimpleJson.parse(response.body())), "error");
            } catch (RuntimeException ignored) {
                error = "";
            }
            return new Refreshed(response.statusCode(), null, null, error);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法访问 Keycloak token 端点", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("访问 Keycloak token 端点被中断", e);
        }
    }

    public static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    public static String jsonEscape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}

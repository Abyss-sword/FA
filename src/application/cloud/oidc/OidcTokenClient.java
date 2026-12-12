package application.cloud.oidc;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import util.SimpleJson;

/**
 * OIDC token / revocation / end-session 端点客户端（public client，不含 client secret）。
 *
 * <p>绝不重试 authorization_code 兑换（授权码一次性）；refresh 同样不自动重试，避免并发轮换
 * 造成 refresh_token 失效。网络错误与协议错误分类为不同异常。</p>
 */
public final class OidcTokenClient {

    /** token 端点成功响应。toString 不含令牌明文。 */
    public record TokenResponse(
            String accessToken,
            String refreshToken,
            String idToken,
            String tokenType,
            String scope,
            Long expiresInSeconds) {

        public TokenResponse {
            accessToken = Objects.requireNonNull(accessToken, "accessToken");
        }

        public String redacted() {
            return "TokenResponse{access=***, refresh=" + (refreshToken == null ? "none" : "***")
                    + ", id=" + (idToken == null ? "none" : "***") + ", tokenType=" + tokenType
                    + ", expiresIn=" + expiresInSeconds + "}";
        }

        @Override
        public String toString() {
            return redacted();
        }
    }

    private final OidcSettings settings;
    private final HttpClient httpClient;
    private final Clock clock;

    public OidcTokenClient(OidcSettings settings, HttpClient httpClient, Clock clock) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public static OidcTokenClient forSettings(OidcSettings settings, Clock clock) {
        return new OidcTokenClient(settings, HttpClient.newBuilder()
                .connectTimeout(settings.httpTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), clock);
    }

    /** 授权码 + PKCE 兑换。 */
    public TokenResponse exchangeCode(OidcProviderMetadata metadata, String code, String codeVerifier) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", settings.redirectUri().toString());
        form.put("client_id", settings.clientId());
        form.put("code_verifier", codeVerifier);
        return postToken(metadata.tokenEndpoint(), form, false);
    }

    /** 刷新令牌；不携带 client secret。 */
    public TokenResponse refresh(OidcProviderMetadata metadata, String refreshToken) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refreshToken);
        form.put("client_id", settings.clientId());
        return postToken(metadata.tokenEndpoint(), form, true);
    }

    /** 撤销 refresh_token；端点未声明时返回 false。revocation 失败不删除本地令牌（由调用方决定）。 */
    public boolean revoke(OidcProviderMetadata metadata, String token) {
        if (metadata.revocationEndpoint() == null) {
            return false;
        }
        Map<String, String> form = new LinkedHashMap<>();
        form.put("token", token);
        form.put("token_type_hint", "refresh_token");
        form.put("client_id", settings.clientId());
        HttpResponse<String> response = OidcHttpSupport.postForm(httpClient, metadata.revocationEndpoint(),
                formEncode(form), settings.httpTimeout());
        int status = response.statusCode();
        if (status == 200 || status == 204) {
            return true;
        }
        throw new OidcTokenException(OidcTokenException.Reason.OTHER, status,
                "revocation 端点返回 HTTP " + status);
    }

    /** RP-Initiated Logout URL；IdP 未声明 end_session_endpoint 时返回 null。 */
    public URI endSessionUri(OidcProviderMetadata metadata, String idToken) {
        if (metadata.endSessionEndpoint() == null) {
            return null;
        }
        StringBuilder url = new StringBuilder(metadata.endSessionEndpoint().toString());
        char separator = metadata.endSessionEndpoint().toString().contains("?") ? '&' : '?';
        if (idToken != null && !idToken.isBlank()) {
            url.append(separator).append("id_token_hint=").append(encode(idToken));
            separator = '&';
        }
        if (settings.postLogoutRedirectUri() != null) {
            url.append(separator).append("post_logout_redirect_uri=")
                    .append(encode(settings.postLogoutRedirectUri().toString()));
            separator = '&';
        }
        url.append(separator).append("client_id=").append(encode(settings.clientId()));
        return URI.create(url.toString());
    }

    private TokenResponse postToken(URI endpoint, Map<String, String> form, boolean refreshing) {
        HttpResponse<String> response = OidcHttpSupport.postForm(httpClient, endpoint, formEncode(form),
                settings.httpTimeout());
        int status = response.statusCode();
        Map<String, Object> json = parseObject(response.body());
        if (status < 200 || status >= 300) {
            throw tokenError(status, json, refreshing);
        }
        String accessToken = string(json, "access_token");
        if (accessToken.isBlank()) {
            throw new OidcTokenException(OidcTokenException.Reason.INVALID_RESPONSE, status,
                    "token 响应缺少 access_token");
        }
        String tokenType = string(json, "token_type");
        if (!tokenType.isBlank() && !"Bearer".equalsIgnoreCase(tokenType)) {
            throw new OidcTokenException(OidcTokenException.Reason.INVALID_RESPONSE, status,
                    "token 响应 token_type 不是 Bearer");
        }
        String refreshToken = optionalString(json, "refresh_token");
        String idToken = optionalString(json, "id_token");
        String scope = optionalString(json, "scope");
        Long expiresIn = null;
        Object expiresInValue = json.get("expires_in");
        if (expiresInValue instanceof Number number) {
            expiresIn = Math.max(0L, number.longValue());
        }
        // 刷新令牌的响应不应包含授权码等其它敏感字段；这里只读取标准字段。
        return new TokenResponse(accessToken, refreshToken, idToken, tokenType, scope, expiresIn);
    }

    private OidcTokenException tokenError(int status, Map<String, Object> json, boolean refreshing) {
        String error = string(json, "error");
        OidcTokenException.Reason reason = switch (error) {
            case "invalid_grant" -> OidcTokenException.Reason.INVALID_GRANT;
            case "invalid_client" -> OidcTokenException.Reason.INVALID_CLIENT;
            case "invalid_request" -> OidcTokenException.Reason.INVALID_REQUEST;
            case "unauthorized_client" -> OidcTokenException.Reason.UNAUTHORIZED_CLIENT;
            default -> status >= 500 ? OidcTokenException.Reason.SERVER_ERROR : OidcTokenException.Reason.OTHER;
        };
        String what = refreshing ? "刷新" : "授权码兑换";
        // 只拼接 error 代码与状态码，不拼接响应正文（可能包含敏感内容）。
        return new OidcTokenException(reason, status,
                what + "失败（HTTP " + status + (error.isBlank() ? "" : "，error=" + error) + "）");
    }

    private static Map<String, Object> parseObject(String body) {
        if (body == null || body.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = SimpleJson.parse(body);
            if (parsed instanceof Map<?, ?> map) {
                Map<String, Object> result = new LinkedHashMap<>();
                map.forEach((k, v) -> result.put(String.valueOf(k), v));
                return result;
            }
        } catch (RuntimeException ignored) {
            // 由调用方根据状态码处理；成功但非法 JSON 会被当缺字段处理。
        }
        return Map.of();
    }

    private static String string(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof String text ? text : "";
    }

    private static String optionalString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    private static String formEncode(Map<String, String> form) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(encode(entry.getKey())).append('=').append(encode(entry.getValue()));
        }
        return builder.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}

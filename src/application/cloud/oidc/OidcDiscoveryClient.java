package application.cloud.oidc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import util.SimpleJson;

/**
 * 从 {@code issuer/.well-known/openid-configuration} 发现 OIDC 端点。
 *
 * <p>安全策略：discovery 返回的 issuer 必须与配置的 issuer 严格一致；所有端点必须是 HTTPS，
 * 本地开发允许 http 但必须位于 loopback；服务端声明 RS256/S256 能力时必须包含它们，
 * 否则拒绝配置（fail closed）。网络错误/5xx 最多重试 {@code discoveryMaxAttempts} 次。</p>
 */
public final class OidcDiscoveryClient {

    private final HttpClient httpClient;
    private final Duration timeout;
    private final int maxAttempts;

    public OidcDiscoveryClient(HttpClient httpClient, Duration timeout, int maxAttempts) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    /** 使用配置自带超时/重试次数构造。 */
    public static OidcDiscoveryClient forSettings(OidcSettings settings) {
        return new OidcDiscoveryClient(HttpClient.newBuilder()
                .connectTimeout(settings.httpTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(),
                settings.httpTimeout(), settings.discoveryMaxAttempts());
    }

    public OidcProviderMetadata discover(OidcSettings settings) {
        Objects.requireNonNull(settings, "settings");
        HttpResponse<String> response = OidcHttpSupport.getJson(
                httpClient, settings.discoveryUri(), timeout, maxAttempts);
        if (response.statusCode() != 200) {
            throw new OidcDiscoveryException("discovery 端点返回 HTTP " + response.statusCode());
        }
        Map<String, Object> json = parseObject(response.body(), "discovery");
        String returnedIssuer = requireString(json, "issuer");
        if (!normalize(returnedIssuer).equals(normalize(settings.issuer().toString()))) {
            throw new OidcDiscoveryException("discovery issuer 与配置不一致");
        }
        URI issuer = validateEndpoint(URI.create(returnedIssuer), "issuer");
        URI authorization = validateEndpoint(requireUri(json, "authorization_endpoint"), "authorization_endpoint");
        URI token = validateEndpoint(requireUri(json, "token_endpoint"), "token_endpoint");
        URI jwks = validateEndpoint(requireUri(json, "jwks_uri"), "jwks_uri");
        URI endSession = optionalUri(json, "end_session_endpoint");
        URI revocation = optionalUri(json, "revocation_endpoint");
        if (endSession != null) {
            endSession = validateEndpoint(endSession, "end_session_endpoint");
        }
        if (revocation != null) {
            revocation = validateEndpoint(revocation, "revocation_endpoint");
        }
        Set<String> algs = stringSet(json.get("id_token_signing_alg_values_supported"));
        if (!algs.isEmpty() && !algs.contains("RS256")) {
            throw new OidcDiscoveryException("IdP 未声明支持 RS256，拒绝配置");
        }
        Set<String> pkceMethods = stringSet(json.get("code_challenge_methods_supported"));
        if (!pkceMethods.isEmpty() && !pkceMethods.contains("S256")) {
            throw new OidcDiscoveryException("IdP 未声明支持 PKCE S256，拒绝配置");
        }
        Set<String> responseTypes = stringSet(json.get("response_types_supported"));
        if (!responseTypes.isEmpty() && !responseTypes.contains("code")) {
            throw new OidcDiscoveryException("IdP 未声明支持授权码模式");
        }
        Set<String> grantTypes = stringSet(json.get("grant_types_supported"));
        if (!grantTypes.isEmpty() && !grantTypes.contains("authorization_code")) {
            throw new OidcDiscoveryException("IdP 未声明支持 authorization_code");
        }
        return new OidcProviderMetadata(issuer, authorization, token, jwks, endSession, revocation, algs, pkceMethods);
    }

    private static Map<String, Object> parseObject(String body, String what) {
        Object parsed;
        try {
            parsed = SimpleJson.parse(body);
        } catch (RuntimeException e) {
            throw new OidcDiscoveryException(what + " 响应不是合法 JSON", e);
        }
        if (!(parsed instanceof Map<?, ?>)) {
            throw new OidcDiscoveryException(what + " 响应不是 JSON object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> object = (Map<String, Object>) parsed;
        return object;
    }

    private static String requireString(Map<String, Object> json, String field) {
        Object value = json.get(field);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new OidcDiscoveryException("discovery 缺少字段: " + field);
        }
        return text;
    }

    private static URI requireUri(Map<String, Object> json, String field) {
        String value = requireString(json, field);
        try {
            return URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new OidcDiscoveryException("discovery 字段不是合法 URI: " + field);
        }
    }

    private static URI optionalUri(Map<String, Object> json, String field) {
        Object value = json.get(field);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text) || text.isBlank()) {
            throw new OidcDiscoveryException("discovery 字段为空: " + field);
        }
        try {
            return URI.create(text);
        } catch (IllegalArgumentException e) {
            throw new OidcDiscoveryException("discovery 字段不是合法 URI: " + field);
        }
    }

    private static Set<String> stringSet(Object value) {
        if (!(value instanceof List<?> list)) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (Object item : list) {
            if (item instanceof String text && !text.isBlank()) {
                result.add(text);
            }
        }
        return Set.copyOf(result);
    }

    private static URI validateEndpoint(URI uri, String field) {
        if (!uri.isAbsolute()) {
            throw new OidcDiscoveryException("discovery 端点必须是绝对 URI: " + field);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean loopback = uri.getHost() != null
                && ("127.0.0.1".equals(uri.getHost()) || "localhost".equalsIgnoreCase(uri.getHost())
                || "::1".equals(uri.getHost()));
        if ("https".equals(scheme) || ("http".equals(scheme) && loopback)) {
            return uri;
        }
        throw new OidcDiscoveryException("discovery 端点必须使用 HTTPS 或 loopback HTTP: " + field);
    }

    private static String normalize(String issuer) {
        String value = issuer == null ? "" : issuer.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }
}

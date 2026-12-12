package application.cloud.oidc;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * 桌面端 OIDC / Cloud API 配置。
 *
 * <p>默认值对齐 3.4-B 本地认证环境（Keycloak 8180、Cloud API 8081、固定 loopback 端口 49213），
 * 可通过系统属性或环境变量覆盖：</p>
 *
 * <pre>
 * fa.oidc.issuerUri                    / FA_OIDC_ISSUER_URI
 * fa.oidc.clientId                     / FA_OIDC_CLIENT_ID
 * fa.oidc.redirectUri                  / FA_OIDC_REDIRECT_URI
 * fa.oidc.postLogoutRedirectUri        / FA_OIDC_POST_LOGOUT_REDIRECT_URI
 * fa.oidc.scopes                       / FA_OIDC_SCOPES（空格分隔）
 * fa.cloud.apiBaseUri                  / FA_CLOUD_API_BASE_URI
 * fa.cloud.apiAudience                 / FA_CLOUD_API_AUDIENCE
 * fa.oidc.httpTimeoutMs                / FA_OIDC_HTTP_TIMEOUT_MS
 * fa.oidc.loopbackTimeoutSeconds       / FA_OIDC_LOOPBACK_TIMEOUT_SECONDS
 * fa.oidc.discoveryMaxAttempts         / FA_OIDC_DISCOVERY_MAX_ATTEMPTS
 * fa.oidc.jwksCacheSeconds             / FA_OIDC_JWKS_CACHE_SECONDS
 * </pre>
 *
 * <p>安全约束：issuer/redirect 只允许 HTTPS；本地开发允许明文 HTTP，但必须严格落在
 * 127.0.0.1 loopback 上。public client 不包含 client secret。</p>
 */
public record OidcSettings(
        URI issuer,
        String clientId,
        URI redirectUri,
        URI postLogoutRedirectUri,
        List<String> scopes,
        URI cloudApiBaseUri,
        String cloudApiAudience,
        Duration httpTimeout,
        Duration loopbackTimeout,
        int discoveryMaxAttempts,
        Duration jwksCacheTtl) {

    public static final String DEFAULT_ISSUER = "http://127.0.0.1:8180/realms/fitnessanalyzer";
    public static final String DEFAULT_CLIENT_ID = "fitnessanalyzer-desktop";
    public static final String DEFAULT_REDIRECT_URI = "http://127.0.0.1:49213/callback";
    public static final String DEFAULT_POST_LOGOUT_REDIRECT_URI = "http://127.0.0.1:49213/logout";
    public static final String DEFAULT_CLOUD_API_BASE_URI = "http://127.0.0.1:8081";
    public static final String DEFAULT_CLOUD_API_AUDIENCE = "fitnessanalyzer-cloud-api";

    public OidcSettings {
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(redirectUri, "redirectUri");
        Objects.requireNonNull(cloudApiBaseUri, "cloudApiBaseUri");
        issuer = normalizeIssuer(issuer);
        requireLoopbackHttp(issuer, "issuer");
        requireHttpsOrLoopback(cloudApiBaseUri, "cloudApiBaseUri");
        if (clientId == null || clientId.isBlank()) {
            throw new OidcConfigurationException("clientId 不能为空");
        }
        clientId = clientId.trim();
        requireLoopbackRedirect(redirectUri, "redirectUri");
        if (postLogoutRedirectUri != null) {
            requireLoopbackRedirect(postLogoutRedirectUri, "postLogoutRedirectUri");
        }
        List<String> normalisedScopes = new ArrayList<>();
        if (scopes != null) {
            for (String scope : scopes) {
                if (scope != null && !scope.isBlank()) {
                    for (String part : scope.trim().split("\\s+")) {
                        if (!part.isBlank() && !normalisedScopes.contains(part)) {
                            normalisedScopes.add(part);
                        }
                    }
                }
            }
        }
        if (normalisedScopes.stream().noneMatch("openid"::equals)) {
            throw new OidcConfigurationException("scopes 必须包含 openid");
        }
        scopes = List.copyOf(normalisedScopes);
        if (cloudApiAudience == null || cloudApiAudience.isBlank()) {
            throw new OidcConfigurationException("cloudApiAudience 不能为空");
        }
        cloudApiAudience = cloudApiAudience.trim();
        httpTimeout = httpTimeout == null ? Duration.ofSeconds(10) : httpTimeout;
        if (httpTimeout.isNegative() || httpTimeout.isZero()) {
            throw new OidcConfigurationException("httpTimeout 必须为正数");
        }
        loopbackTimeout = loopbackTimeout == null ? Duration.ofSeconds(180) : loopbackTimeout;
        if (loopbackTimeout.isNegative() || loopbackTimeout.isZero()) {
            throw new OidcConfigurationException("loopbackTimeout 必须为正数");
        }
        if (discoveryMaxAttempts < 1 || discoveryMaxAttempts > 5) {
            throw new OidcConfigurationException("discoveryMaxAttempts 必须在 1..5");
        }
        jwksCacheTtl = jwksCacheTtl == null ? Duration.ofMinutes(10) : jwksCacheTtl;
        if (jwksCacheTtl.isNegative()) {
            throw new OidcConfigurationException("jwksCacheTtl 不能为负");
        }
    }

    /** 使用系统属性 + 环境变量构造配置。 */
    public static OidcSettings fromEnvironment() {
        return fromEnvironment(System.getProperties(), System.getenv());
    }

    /** 可注入的配置读取入口，便于测试（属性优先于环境变量）。 */
    public static OidcSettings fromEnvironment(Properties properties, Map<String, String> environment) {
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(environment, "environment");
        String issuer = get(properties, environment, "fa.oidc.issuerUri", "FA_OIDC_ISSUER_URI", DEFAULT_ISSUER);
        String clientId = get(properties, environment, "fa.oidc.clientId", "FA_OIDC_CLIENT_ID", DEFAULT_CLIENT_ID);
        String redirect = get(properties, environment, "fa.oidc.redirectUri", "FA_OIDC_REDIRECT_URI", DEFAULT_REDIRECT_URI);
        String logout = get(properties, environment, "fa.oidc.postLogoutRedirectUri", "FA_OIDC_POST_LOGOUT_REDIRECT_URI",
                DEFAULT_POST_LOGOUT_REDIRECT_URI);
        String scopes = get(properties, environment, "fa.oidc.scopes", "FA_OIDC_SCOPES", "openid profile email");
        String apiBase = get(properties, environment, "fa.cloud.apiBaseUri", "FA_CLOUD_API_BASE_URI",
                DEFAULT_CLOUD_API_BASE_URI);
        String audience = get(properties, environment, "fa.cloud.apiAudience", "FA_CLOUD_API_AUDIENCE",
                DEFAULT_CLOUD_API_AUDIENCE);
        long httpTimeoutMs = getLong(properties, environment, "fa.oidc.httpTimeoutMs", "FA_OIDC_HTTP_TIMEOUT_MS", 10_000);
        long loopbackSeconds = getLong(properties, environment, "fa.oidc.loopbackTimeoutSeconds",
                "FA_OIDC_LOOPBACK_TIMEOUT_SECONDS", 180);
        int attempts = (int) Math.min(Integer.MAX_VALUE,
                getLong(properties, environment, "fa.oidc.discoveryMaxAttempts", "FA_OIDC_DISCOVERY_MAX_ATTEMPTS", 2));
        long jwksSeconds = getLong(properties, environment, "fa.oidc.jwksCacheSeconds", "FA_OIDC_JWKS_CACHE_SECONDS", 600);
        return new OidcSettings(
                parseUri(issuer, "issuer"),
                clientId,
                parseUri(redirect, "redirectUri"),
                logout == null || logout.isBlank() ? null : parseUri(logout, "postLogoutRedirectUri"),
                List.of(scopes.split("\\s+")),
                parseUri(apiBase, "apiBaseUri"),
                audience,
                Duration.ofMillis(httpTimeoutMs),
                Duration.ofSeconds(loopbackSeconds),
                attempts,
                Duration.ofSeconds(jwksSeconds));
    }

    /** Cloud API 根地址，供客户端做 URI 拼接（不带结尾斜杠）。 */
    public URI cloudApiRoot() {
        String value = cloudApiBaseUri.toString();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return URI.create(value);
    }

    /** RFC 8414/OIDC discovery 地址：issuer + "/.well-known/openid-configuration"。 */
    public URI discoveryUri() {
        return URI.create(issuer + "/.well-known/openid-configuration");
    }

    /** 授权请求 scope（空格分隔）。 */
    public String scopeString() {
        return String.join(" ", scopes);
    }

    private static URI normalizeIssuer(URI issuer) {
        String value = issuer.toString().trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return URI.create(value);
    }

    private static void requireLoopbackHttp(URI uri, String name) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) {
            return;
        }
        if ("http".equals(scheme) && isLoopbackHost(uri.getHost())) {
            return;
        }
        throw new OidcConfigurationException(name + " 必须是 HTTPS，或本地开发用的 http://127.0.0.1");
    }

    private static void requireHttpsOrLoopback(URI uri, String name) {
        if (uri.getScheme() == null) {
            throw new OidcConfigurationException(name + " 必须是绝对 URI");
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) {
            return;
        }
        if ("http".equals(scheme) && isLoopbackHost(uri.getHost())) {
            return;
        }
        throw new OidcConfigurationException(name + " 必须是 HTTPS，或本地开发用的 http://127.0.0.1");
    }

    private static void requireLoopbackRedirect(URI uri, String name) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new OidcConfigurationException(name + " 必须是 http(s) URI");
        }
        if (!isLoopbackHost(uri.getHost())) {
            throw new OidcConfigurationException(name + " 必须指向 127.0.0.1 loopback");
        }
        if (uri.getPort() <= 0) {
            throw new OidcConfigurationException(name + " 必须显式包含端口");
        }
        if (uri.getPath() == null || uri.getPath().isBlank()) {
            throw new OidcConfigurationException(name + " 必须包含回调路径");
        }
        if (uri.getFragment() != null) {
            throw new OidcConfigurationException(name + " 不能包含 fragment");
        }
    }

    private static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String value = host.toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(value) || "localhost".equals(value) || "::1".equals(value);
    }

    private static URI parseUri(String value, String name) {
        try {
            return URI.create(value.trim());
        } catch (IllegalArgumentException e) {
            throw new OidcConfigurationException(name + " 不是合法 URI");
        }
    }

    private static String get(Properties properties, Map<String, String> environment,
                              String propertyKey, String environmentKey, String fallback) {
        String fromProperty = properties.getProperty(propertyKey);
        if (fromProperty != null && !fromProperty.isBlank()) {
            return fromProperty.trim();
        }
        String fromEnvironment = environment.get(environmentKey);
        if (fromEnvironment != null && !fromEnvironment.isBlank()) {
            return fromEnvironment.trim();
        }
        return fallback;
    }

    private static long getLong(Properties properties, Map<String, String> environment,
                                String propertyKey, String environmentKey, long fallback) {
        String value = get(properties, environment, propertyKey, environmentKey, Long.toString(fallback));
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new OidcConfigurationException(propertyKey + "/" + environmentKey + " 必须是整数");
        }
    }
}

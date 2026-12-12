package application.cloud.oidc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import util.SimpleJson;

/**
 * JWKS 获取/解析与带 TTL 的缓存。
 *
 * <p>只接受 RS256 的 RSA 签名公钥；遇到未知 kid 时最多再刷新一次 JWKS。
 * 网络失败时如果旧缓存里仍有该 kid，允许用旧缓存完成验签（可用性），否则 fail closed。</p>
 */
public final class JwksClient {

    /** 解析后的 JWKS：kid -> RSA 公钥。 */
    public record JwkSet(Map<String, RSAPublicKey> keys) {
        public JwkSet {
            keys = Map.copyOf(keys == null ? Map.of() : keys);
        }
    }

    private final HttpClient httpClient;
    private final Duration timeout;
    private final int maxAttempts;

    public JwksClient(HttpClient httpClient, Duration timeout, int maxAttempts) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    public JwkSet fetch(URI jwksUri) {
        Objects.requireNonNull(jwksUri, "jwksUri");
        HttpResponse<String> response = OidcHttpSupport.getJson(httpClient, jwksUri, timeout, maxAttempts);
        if (response.statusCode() != 200) {
            throw new OidcDiscoveryException("JWKS 端点返回 HTTP " + response.statusCode());
        }
        return parse(response.body());
    }

    /** 解析 JWKS JSON；没有可用 RS256 密钥或 kid 重复时失败。 */
    public static JwkSet parse(String json) {
        Object parsed;
        try {
            parsed = SimpleJson.parse(json);
        } catch (RuntimeException e) {
            throw new OidcDiscoveryException("JWKS 不是合法 JSON", e);
        }
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new OidcDiscoveryException("JWKS 不是 JSON object");
        }
        Object keysValue = root.get("keys");
        if (!(keysValue instanceof List<?> keys)) {
            throw new OidcDiscoveryException("JWKS 缺少 keys 数组");
        }
        Map<String, RSAPublicKey> result = new LinkedHashMap<>();
        for (Object item : keys) {
            if (!(item instanceof Map<?, ?> rawKey)) {
                continue;
            }
            Map<String, Object> key = new LinkedHashMap<>();
            rawKey.forEach((k, v) -> key.put(String.valueOf(k), v));
            if (!"RSA".equals(key.get("kty"))) {
                continue;
            }
            Object use = key.get("use");
            if (use != null && !"sig".equals(use)) {
                continue;
            }
            Object alg = key.get("alg");
            if (alg != null && !JwtVerifier.ALGORITHM.equals(alg)) {
                continue;
            }
            Object kidValue = key.get("kid");
            Object nValue = key.get("n");
            Object eValue = key.get("e");
            if (!(kidValue instanceof String kid) || kid.isBlank()
                    || !(nValue instanceof String n) || n.isBlank()
                    || !(eValue instanceof String e) || e.isBlank()) {
                continue;
            }
            RSAPublicKey publicKey = JwtVerifier.rsaPublicKey(n, e);
            if (result.putIfAbsent(kid, publicKey) != null) {
                throw new OidcDiscoveryException("JWKS 包含重复 kid");
            }
        }
        if (result.isEmpty()) {
            throw new OidcDiscoveryException("JWKS 没有可用的 RS256 签名密钥");
        }
        return new JwkSet(result);
    }

    /** 带 TTL 缓存、未知 kid 自动刷新一次的解析器。 */
    public static final class CachingProvider implements JwtVerifier.SigningKeyResolver {

        private final JwksClient client;
        private final URI jwksUri;
        private final Duration ttl;
        private final Clock clock;
        private JwkSet cached;
        private Instant fetchedAt;

        public CachingProvider(JwksClient client, URI jwksUri, Duration ttl, Clock clock) {
            this.client = Objects.requireNonNull(client, "client");
            this.jwksUri = Objects.requireNonNull(jwksUri, "jwksUri");
            this.ttl = Objects.requireNonNull(ttl, "ttl");
            this.clock = Objects.requireNonNull(clock, "clock");
        }

        @Override
        public synchronized RSAPublicKey resolve(String keyId) throws JwtVerifier.ValidationException {
            if (keyId == null || keyId.isBlank()) {
                throw new JwtVerifier.ValidationException(JwtVerifier.Failure.UNKNOWN_KID, "JWT 缺少 kid");
            }
            JwkSet current = cached;
            if (current == null || isStale()) {
                current = refreshOrReuse(keyId);
            }
            RSAPublicKey key = current.keys().get(keyId);
            if (key == null) {
                // 未知 kid：刷新一次（可能 IdP 轮换了密钥）。
                current = refreshOrReuse(keyId);
                key = current.keys().get(keyId);
            }
            if (key == null) {
                throw new JwtVerifier.ValidationException(JwtVerifier.Failure.UNKNOWN_KID, "JWKS 中不存在该 kid");
            }
            return key;
        }

        /** 清空缓存（测试/登出后可调用）。 */
        public synchronized void invalidate() {
            cached = null;
            fetchedAt = null;
        }

        private boolean isStale() {
            if (ttl.isZero()) {
                return true;
            }
            return fetchedAt == null || fetchedAt.plus(ttl).isBefore(clock.instant());
        }

        private JwkSet refreshOrReuse(String keyId) {
            try {
                JwkSet fresh = client.fetch(jwksUri);
                cached = fresh;
                fetchedAt = clock.instant();
                return fresh;
            } catch (CloudAuthException e) {
                // 刷新失败：旧缓存里有该 kid 时继续用（离线容忍），否则传播失败。
                if (cached != null && cached.keys().containsKey(keyId)) {
                    return cached;
                }
                throw e;
            }
        }
    }
}

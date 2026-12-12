package application.cloud.oidc;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import util.SimpleJson;

/**
 * 独立的 JWT 校验器（只接受 RS256）。
 *
 * <p>校验项：三段式/JWT 头、alg 必须为 RS256（拒绝 none/HS/其他）、kid 必须能解析、
 * RSA 签名、iss、aud 包含期望 audience、azp（若存在）等于 clientId、exp/iat/nbf（60s 时钟偏差）、
 * ID Token 的 nonce、sub 非空。任何一项失败都抛 {@link ValidationException}，且不返回部分 claims。</p>
 *
 * <p>本类不做网络请求；JWKS 由 {@link JwksClient.CachingProvider} 等实现
 * {@link SigningKeyResolver} 注入，便于单测。</p>
 */
public final class JwtVerifier {

    /** 允许的签名算法：只允许 RS256。 */
    public static final String ALGORITHM = "RS256";

    /** 签名公钥解析器；unknown kid 抛 {@link ValidationException}。 */
    public interface SigningKeyResolver {
        RSAPublicKey resolve(String keyId) throws ValidationException;
    }

    /** 期望的 claim 约束。 */
    public record Expectations(String issuer, String audience, String authorizedParty,
                               String nonce, boolean requireNonce) {

        public Expectations {
            Objects.requireNonNull(issuer, "issuer");
            Objects.requireNonNull(audience, "audience");
        }

        public static Expectations idToken(String issuer, String clientId, String nonce) {
            return new Expectations(issuer, clientId, clientId, nonce, true);
        }

        public static Expectations accessToken(String issuer, String audience, String clientId) {
            return new Expectations(issuer, audience, clientId, null, false);
        }
    }

    /** 校验失败原因（稳定枚举，便于测试与 UI 分类）。 */
    public enum Failure {
        MALFORMED,
        UNSUPPORTED_ALGORITHM,
        UNKNOWN_KID,
        SIGNATURE_INVALID,
        ISSUER_MISMATCH,
        AUDIENCE_MISMATCH,
        AUTHORIZED_PARTY_MISMATCH,
        TOKEN_EXPIRED,
        TOKEN_NOT_YET_VALID,
        NONCE_MISMATCH,
        MISSING_CLAIM,
        INVALID_CLAIM_TYPE,
        SUBJECT_MISMATCH
    }

    /** JWT 校验异常；message 只包含失败类别与 claim 名称。 */
    public static final class ValidationException extends CloudAuthException {
        private final Failure failure;

        public ValidationException(Failure failure, String message) {
            super(CloudAuthErrorCode.JWT_INVALID, message);
            this.failure = Objects.requireNonNull(failure, "failure");
        }

        public Failure failure() {
            return failure;
        }
    }

    /** 校验通过的 JWT。toString 不输出原始令牌。 */
    public record VerifiedJwt(Map<String, Object> claims, String subject, String issuer,
                              List<String> audience, String authorizedParty, String nonce,
                              Instant expiresAt, Instant issuedAt, String tokenId) {

        public VerifiedJwt {
            claims = claims == null ? Map.of() : java.util.Collections.unmodifiableMap(
                    new LinkedHashMap<>(claims));
            audience = List.copyOf(audience == null ? List.of() : audience);
        }

        @Override
        public String toString() {
            return "VerifiedJwt{sub=***, iss=" + issuer + ", aud=" + audience + ", exp=" + expiresAt + "}";
        }

        public String stringClaim(String name) {
            Object value = claims.get(name);
            return value instanceof String text ? text : null;
        }
    }

    private final SigningKeyResolver keyResolver;
    private final Clock clock;
    private final Duration allowedClockSkew;

    public JwtVerifier(SigningKeyResolver keyResolver) {
        this(keyResolver, Clock.systemUTC(), Duration.ofSeconds(60));
    }

    public JwtVerifier(SigningKeyResolver keyResolver, Clock clock, Duration allowedClockSkew) {
        this.keyResolver = Objects.requireNonNull(keyResolver, "keyResolver");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.allowedClockSkew = Objects.requireNonNull(allowedClockSkew, "allowedClockSkew");
    }

    public VerifiedJwt verify(String token, Expectations expectations) {
        Objects.requireNonNull(expectations, "expectations");
        if (token == null || token.isBlank()) {
            throw new ValidationException(Failure.MALFORMED, "JWT 为空");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new ValidationException(Failure.MALFORMED, "JWT 必须是三段式");
        }
        Map<String, Object> header = parsePart(parts[0], "JWT 头");
        Object alg = header.get("alg");
        if (!(alg instanceof String algorithm) || !ALGORITHM.equals(algorithm)) {
            throw new ValidationException(Failure.UNSUPPORTED_ALGORITHM, "JWT alg 只允许 RS256");
        }
        Object kidValue = header.get("kid");
        if (!(kidValue instanceof String kid) || kid.isBlank()) {
            throw new ValidationException(Failure.UNKNOWN_KID, "JWT 缺少 kid");
        }
        RSAPublicKey publicKey = keyResolver.resolve(kid);

        byte[] signature;
        try {
            signature = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException e) {
            throw new ValidationException(Failure.MALFORMED, "JWT 签名不是合法 base64url");
        }
        boolean valid;
        try {
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(publicKey);
            verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            valid = verifier.verify(signature);
        } catch (Exception e) {
            throw new ValidationException(Failure.SIGNATURE_INVALID, "JWT 签名校验失败");
        }
        if (!valid) {
            throw new ValidationException(Failure.SIGNATURE_INVALID, "JWT 签名不匹配");
        }

        Map<String, Object> claims = parsePart(parts[1], "JWT claims");
        String issuer = claimString(claims, "iss");
        if (!expectations.issuer().equals(issuer)) {
            throw new ValidationException(Failure.ISSUER_MISMATCH, "JWT issuer 不匹配");
        }
        List<String> audience = claimAudience(claims.get("aud"));
        if (!audience.contains(expectations.audience())) {
            throw new ValidationException(Failure.AUDIENCE_MISMATCH, "JWT audience 不匹配");
        }
        Object azpValue = claims.get("azp");
        String authorizedParty = null;
        if (azpValue != null) {
            if (!(azpValue instanceof String text) || text.isBlank()) {
                throw new ValidationException(Failure.INVALID_CLAIM_TYPE, "azp 必须是字符串");
            }
            authorizedParty = text;
            if (expectations.authorizedParty() != null && !expectations.authorizedParty().equals(text)) {
                throw new ValidationException(Failure.AUTHORIZED_PARTY_MISMATCH, "JWT azp 不匹配");
            }
        }

        Instant now = clock.instant();
        Instant expiresAt = Instant.ofEpochSecond(requiredEpoch(claims, "exp"));
        if (expiresAt.plus(allowedClockSkew).compareTo(now) <= 0) {
            throw new ValidationException(Failure.TOKEN_EXPIRED, "JWT 已过期");
        }
        Instant issuedAt = Instant.ofEpochSecond(requiredEpoch(claims, "iat"));
        if (issuedAt.minus(allowedClockSkew).compareTo(now) > 0) {
            throw new ValidationException(Failure.TOKEN_NOT_YET_VALID, "JWT iat 位于未来");
        }
        Object nbfValue = claims.get("nbf");
        if (nbfValue != null) {
            Instant notBefore = Instant.ofEpochSecond(epoch(nbfValue, "nbf"));
            if (notBefore.minus(allowedClockSkew).compareTo(now) > 0) {
                throw new ValidationException(Failure.TOKEN_NOT_YET_VALID, "JWT 尚未生效");
            }
        }
        String nonce = null;
        Object nonceValue = claims.get("nonce");
        if (nonceValue != null) {
            if (!(nonceValue instanceof String text)) {
                throw new ValidationException(Failure.INVALID_CLAIM_TYPE, "nonce 必须是字符串");
            }
            nonce = text;
        }
        if (expectations.requireNonce()) {
            if (expectations.nonce() == null || !expectations.nonce().equals(nonce)) {
                throw new ValidationException(Failure.NONCE_MISMATCH, "JWT nonce 不匹配");
            }
        }
        String subject = claimString(claims, "sub");
        if (subject.isBlank()) {
            throw new ValidationException(Failure.MISSING_CLAIM, "JWT 缺少 sub");
        }
        String tokenId = claims.get("jti") instanceof String jti ? jti : null;
        return new VerifiedJwt(claims, subject, issuer, audience, authorizedParty, nonce, expiresAt, issuedAt,
                tokenId);
    }

    private static Map<String, Object> parsePart(String part, String what) {
        try {
            byte[] json = Base64.getUrlDecoder().decode(part);
            Object parsed = SimpleJson.parse(new String(json, StandardCharsets.UTF_8));
            if (!(parsed instanceof Map<?, ?> map)) {
                throw new ValidationException(Failure.MALFORMED, what + " 不是 JSON object");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> result.put(String.valueOf(key), value));
            return result;
        } catch (IllegalArgumentException e) {
            throw new ValidationException(Failure.MALFORMED, what + " 不是合法 base64url/JSON");
        }
    }

    private static String claimString(Map<String, Object> claims, String name) {
        Object value = claims.get(name);
        if (!(value instanceof String text)) {
            throw new ValidationException(Failure.MISSING_CLAIM, "JWT 缺少 " + name);
        }
        return text;
    }

    private static List<String> claimAudience(Object value) {
        if (value instanceof String text) {
            if (text.isBlank()) {
                throw new ValidationException(Failure.MISSING_CLAIM, "JWT 缺少 aud");
            }
            return List.of(text);
        }
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof String text && !text.isBlank()) {
                    result.add(text);
                }
            }
            if (result.isEmpty()) {
                throw new ValidationException(Failure.MISSING_CLAIM, "JWT 缺少 aud");
            }
            return result;
        }
        throw new ValidationException(Failure.MISSING_CLAIM, "JWT 缺少 aud");
    }

    private static long requiredEpoch(Map<String, Object> claims, String name) {
        Object value = claims.get(name);
        if (value == null) {
            throw new ValidationException(Failure.MISSING_CLAIM, "JWT 缺少 " + name);
        }
        return epoch(value, name);
    }

    private static long epoch(Object value, String name) {
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (!Double.isFinite(raw)) {
                throw new ValidationException(Failure.INVALID_CLAIM_TYPE, name + " 不是有限数字");
            }
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                throw new ValidationException(Failure.INVALID_CLAIM_TYPE, name + " 不是数字");
            }
        }
        throw new ValidationException(Failure.INVALID_CLAIM_TYPE, name + " 不是数字");
    }

    /** JWK 的 RSA 模数/指数工具（供 JWKS 解析复用）。 */
    static RSAPublicKey rsaPublicKey(String modulusBase64Url, String exponentBase64Url) {
        try {
            BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(modulusBase64Url));
            BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(exponentBase64Url));
            return (RSAPublicKey) java.security.KeyFactory.getInstance("RSA")
                    .generatePublic(new java.security.spec.RSAPublicKeySpec(modulus, exponent));
        } catch (Exception e) {
            throw new ValidationException(Failure.MALFORMED, "JWK RSA 参数非法");
        }
    }
}

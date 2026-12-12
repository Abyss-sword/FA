package cloud.support;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 测试用 RSA 密钥：签发 RS256 JWT 与 JWKS。 */
public final class TestRsaKey {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final KeyPair keyPair;
    private final String kid;

    public TestRsaKey(String kid) {
        this.kid = kid;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            this.keyPair = generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("无法生成测试 RSA 密钥", e);
        }
    }

    public String kid() {
        return kid;
    }

    public RSAPublicKey publicKey() {
        return (RSAPublicKey) keyPair.getPublic();
    }

    /** 使用给定 header（自动补 alg/kid/typ）与 claims 签发 JWT。 */
    public String sign(Map<String, Object> extraHeaders, Map<String, Object> claims) {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "RS256");
        header.put("kid", kid);
        header.put("typ", "JWT");
        if (extraHeaders != null) {
            header.putAll(extraHeaders);
        }
        try {
            String headerPart = B64.encodeToString(Json.object(header).getBytes(StandardCharsets.UTF_8));
            String payloadPart = B64.encodeToString(Json.object(claims).getBytes(StandardCharsets.UTF_8));
            String signingInput = headerPart + "." + payloadPart;
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(keyPair.getPrivate());
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signingInput + "." + B64.encodeToString(signature.sign());
        } catch (Exception e) {
            throw new IllegalStateException("无法签发测试 JWT", e);
        }
    }

    public String sign(Map<String, Object> claims) {
        return sign(null, claims);
    }

    /** 单个 JWK 的 map。 */
    public Map<String, Object> jwkMap() {
        RSAPublicKey key = publicKey();
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("use", "sig");
        jwk.put("alg", "RS256");
        jwk.put("kid", kid);
        jwk.put("n", B64.encodeToString(unsigned(key.getModulus().toByteArray())));
        jwk.put("e", B64.encodeToString(unsigned(key.getPublicExponent().toByteArray())));
        return jwk;
    }

    /** JWKS JSON。 */
    public String jwksJson() {
        return Json.object(Map.of("keys", List.of(jwkMap())));
    }

    /** 构造任意 header/claims 的 JWT（用于 alg=none/HS256 等负例；不签名）。 */
    public static String unsignedJwt(Map<String, Object> header, Map<String, Object> claims) {
        String headerPart = B64.encodeToString(Json.object(header).getBytes(StandardCharsets.UTF_8));
        String payloadPart = B64.encodeToString(Json.object(claims).getBytes(StandardCharsets.UTF_8));
        return headerPart + "." + payloadPart + ".";
    }

    private static byte[] unsigned(byte[] bytes) {
        if (bytes.length > 1 && bytes[0] == 0) {
            return java.util.Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return bytes;
    }
}

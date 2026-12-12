package application.cloud.oidc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.util.regex.Pattern;

/** RFC 7636 PKCE (S256) 工具。 */
public final class Pkce {

    /** RFC 7636 §4.1：43..128 个 unreserved 字符。 */
    public static final Pattern VERIFIER_PATTERN = Pattern.compile("^[A-Za-z0-9\\-._~]{43,128}$");

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private Pkce() {
    }

    /** 生成默认长度（64 字符）的 verifier：32 字节随机数的 base64url（无填充）。 */
    public static String generateVerifier() {
        byte[] bytes = new byte[48];
        RANDOM.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    /** 生成一次性 state/nonce（32 字节随机数，base64url 无填充）。 */
    public static String generateRandomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    /** S256：BASE64URL(SHA256(ASCII(verifier)))，无填充。 */
    public static String challengeS256(String verifier) {
        Objects.requireNonNull(verifier, "verifier");
        if (!VERIFIER_PATTERN.matcher(verifier).matches()) {
            throw new IllegalArgumentException("PKCE verifier 必须为 43..128 个 unreserved 字符");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return URL_ENCODER.encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }

    /** 校验任意 verifier 是否符合 RFC 7636 字符集/长度。 */
    public static boolean isValidVerifier(String verifier) {
        return verifier != null && VERIFIER_PATTERN.matcher(verifier).matches();
    }
}

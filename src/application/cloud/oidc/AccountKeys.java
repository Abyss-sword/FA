package application.cloud.oidc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 由 OIDC issuer + subject 派生 CloudTokenStore 的稳定账号键。 */
public final class AccountKeys {

    private AccountKeys() {
    }

    /**
     * accountKey = lowercase_hex(SHA-256(UTF-8(issuer) + NUL + UTF-8(subject)))。
     *
     * <p>该键不包含令牌，可安全地作为存储键/日志字段（但仍不包含 subject 原文）。</p>
     */
    public static String derive(String issuer, String subject) {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("issuer 不能为空");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("subject 不能为空");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(issuer.trim().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(subject.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }
}

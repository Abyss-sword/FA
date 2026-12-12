package application.cloud.oidc;

import application.cloud.CloudTokens;
import java.util.Map;
import java.util.Objects;

/**
 * 一次成功授权的结果：令牌（必须交给 CloudTokenStore 保存）+ 已校验的身份信息。
 *
 * <p>{@link #toString()} 不包含令牌或 subject 原文。</p>
 */
public record AuthorizationResult(
        CloudTokens tokens,
        JwtVerifier.VerifiedJwt idToken,
        JwtVerifier.VerifiedJwt accessToken,
        String issuer,
        String subject,
        String email,
        String displayName,
        String accountKey) {

    public AuthorizationResult {
        Objects.requireNonNull(tokens, "tokens");
        Objects.requireNonNull(idToken, "idToken");
        Objects.requireNonNull(accessToken, "accessToken");
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(accountKey, "accountKey");
    }

    /** 不含令牌的展示用摘要。 */
    public String redacted() {
        return "AuthorizationResult{issuer=" + issuer + ", subject=***, email="
                + (email == null ? "none" : "***") + ", expiresAt="
                + tokens.expiresAtEpochSeconds() + "}";
    }

    @Override
    public String toString() {
        return redacted();
    }

    /** 从 ID Token claims 取展示字段（仅用于本地 UI，不写日志）。 */
    public static String claim(Map<String, Object> claims, String name) {
        Object value = claims.get(name);
        return value instanceof String text && !text.isBlank() ? text : null;
    }
}

package application.cloud;

/**
 * 云账号令牌快照。
 *
 * <p>只允许由 {@link CloudTokenStore} 写入操作系统安全凭据存储；禁止写入 identity.db、
 * 普通偏好文件、日志或业务备份。字段可能在刷新/轮换后变化，调用方必须使用返回的新快照。</p>
 */
public record CloudTokens(String accessToken, String refreshToken, String idToken,
                          String tokenType, long expiresAtEpochSeconds, String scope) {

    public CloudTokens {
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException("accessToken 不能为空");
        }
        tokenType = tokenType == null || tokenType.isBlank() ? "Bearer" : tokenType.trim();
        scope = scope == null ? "" : scope;
    }

    /** 隐藏敏感字段的字符串形式，用于日志/断言（绝不输出令牌内容）。 */
    @Override
    public String toString() {
        return redacted();
    }

    public String redacted() {
        return "CloudTokens{access=***, refresh=" + (refreshToken == null ? "none" : "***")
                + ", id=" + (idToken == null ? "none" : "***") + ", expiresAt="
                + expiresAtEpochSeconds + ", scope=" + scope + "}";
    }
}
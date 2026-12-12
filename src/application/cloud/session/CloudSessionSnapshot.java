package application.cloud.session;

import java.util.Objects;

/**
 * 对外暴露的云会话快照——绝不包含 access/refresh/id token 明文。
 *
 * @param state                当前状态
 * @param issuer               OIDC issuer（未登录时为空）
 * @param subject              账号 subject（未登录时为空；UI 展示用，不写日志）
 * @param email                账号邮箱（未登录时为空）
 * @param displayName          显示名（未登录时为空）
 * @param accountKey           由 issuer+sub 派生的稳定存储键（SHA-256 hex）
 * @param expiresAtEpochSeconds access token 过期时间（无令牌为 0）
 * @param hasRefreshToken      是否持有 refresh token（只暴露布尔值）
 * @param lastErrorCode        最近一次失败的错误码（成功时为 null）
 */
public record CloudSessionSnapshot(
        CloudSessionState state,
        String issuer,
        String subject,
        String email,
        String displayName,
        String accountKey,
        long expiresAtEpochSeconds,
        boolean hasRefreshToken,
        String lastErrorCode) {

    public CloudSessionSnapshot {
        Objects.requireNonNull(state, "state");
        lastErrorCode = lastErrorCode == null || lastErrorCode.isBlank() ? null : lastErrorCode;
    }

    /** 是否已登录（含离线/服务不可用但仍有本地会话）。 */
    public boolean hasSession() {
        return state == CloudSessionState.AUTHENTICATED
                || state == CloudSessionState.OFFLINE_SESSION
                || state == CloudSessionState.SERVICE_UNAVAILABLE
                || state == CloudSessionState.EXPIRED;
    }

    /** 没有令牌明文的字符串形式。 */
    @Override
    public String toString() {
        return "CloudSessionSnapshot{state=" + state + ", issuer=" + issuer
                + ", hasRefreshToken=" + hasRefreshToken + ", expiresAt=" + expiresAtEpochSeconds
                + ", lastErrorCode=" + lastErrorCode + "}";
    }
}

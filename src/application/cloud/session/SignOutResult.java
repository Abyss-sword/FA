package application.cloud.session;

/**
 * 登出结果。
 *
 * @param tokensDeleted      本地令牌是否已删除（无论撤销成功与否都必须尝试删除）
 * @param revoked            revocation 端点是否成功撤销 refresh_token
 * @param endSessionOpened  是否打开了 IdP end_session URL
 * @param errorCode          失败类别（成功为 null）；绝不包含令牌
 */
public record SignOutResult(boolean tokensDeleted, boolean revoked,
                            boolean endSessionOpened, String errorCode) {
}

package application.cloud.api;

/** Cloud API 客户端结果分类（UI 据此显示状态，不抛异常到本地业务）。 */
public enum CloudApiErrorCode {
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    CONFLICT,
    BAD_REQUEST,
    RATE_LIMITED,
    SERVER_ERROR,
    SERVICE_UNAVAILABLE,
    NETWORK_ERROR,
    INVALID_RESPONSE,
    TOKEN_STORE_UNAVAILABLE,
    CONFIGURATION
}

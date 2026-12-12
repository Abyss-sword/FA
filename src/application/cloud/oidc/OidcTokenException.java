package application.cloud.oidc;

/** token/revocation 端点的协议错误。 */
public final class OidcTokenException extends CloudAuthException {

    /** token 端点错误原因；只保存稳定错误码，不保存响应原文。 */
    public enum Reason {
        INVALID_GRANT,
        INVALID_CLIENT,
        INVALID_REQUEST,
        UNAUTHORIZED_CLIENT,
        SERVER_ERROR,
        INVALID_RESPONSE,
        OTHER
    }

    private final Reason reason;
    private final int httpStatus;

    public OidcTokenException(Reason reason, int httpStatus, String message) {
        super(reason == Reason.INVALID_GRANT ? CloudAuthErrorCode.INVALID_GRANT
                : CloudAuthErrorCode.TOKEN_ENDPOINT_ERROR, message);
        this.reason = reason;
        this.httpStatus = httpStatus;
    }

    public Reason reason() {
        return reason;
    }

    public int httpStatus() {
        return httpStatus;
    }
}

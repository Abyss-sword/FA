package application.cloud.oidc;

/** 等待授权回调/远端响应超时。 */
public final class OidcTimeoutException extends CloudAuthException {

    public OidcTimeoutException(String message) {
        super(CloudAuthErrorCode.TIMEOUT, message);
    }

    public OidcTimeoutException(String message, Throwable cause) {
        super(CloudAuthErrorCode.TIMEOUT, message, cause);
    }
}

package application.cloud.oidc;

/** 授权流程被取消（用户取消或应用关闭）。 */
public final class OidcCancelledException extends CloudAuthException {

    public OidcCancelledException(String message) {
        super(CloudAuthErrorCode.CANCELLED, message);
    }
}

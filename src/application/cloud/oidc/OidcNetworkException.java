package application.cloud.oidc;

/** 与 IdP 的网络传输失败（连接拒绝、TLS、读超时等）。 */
public final class OidcNetworkException extends CloudAuthException {

    public OidcNetworkException(String message, Throwable cause) {
        super(CloudAuthErrorCode.NETWORK, message, cause);
    }

    public OidcNetworkException(String message) {
        super(CloudAuthErrorCode.NETWORK, message);
    }
}

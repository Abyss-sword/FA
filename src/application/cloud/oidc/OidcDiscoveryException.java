package application.cloud.oidc;

/** discovery/JWKS 获取失败或文档不符合契约。 */
public final class OidcDiscoveryException extends CloudAuthException {

    public OidcDiscoveryException(String message) {
        super(CloudAuthErrorCode.DISCOVERY_FAILED, message);
    }

    public OidcDiscoveryException(String message, Throwable cause) {
        super(CloudAuthErrorCode.DISCOVERY_FAILED, message, cause);
    }
}

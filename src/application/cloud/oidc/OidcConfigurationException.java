package application.cloud.oidc;

/** OIDC 配置缺失或非法。 */
public final class OidcConfigurationException extends CloudAuthException {

    public OidcConfigurationException(String message) {
        super(CloudAuthErrorCode.CONFIGURATION_INVALID, message);
    }
}

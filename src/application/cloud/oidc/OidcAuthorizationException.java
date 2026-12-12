package application.cloud.oidc;

/** 浏览器授权阶段的失败：拒绝、state 不匹配、非法回调、浏览器/端口不可用。 */
public final class OidcAuthorizationException extends CloudAuthException {

    private final String providerError;

    public OidcAuthorizationException(CloudAuthErrorCode code, String message) {
        this(code, message, null);
    }

    public OidcAuthorizationException(CloudAuthErrorCode code, String message, String providerError) {
        super(code, message);
        this.providerError = providerError;
    }

    /** IdP 返回的 OAuth error 代码（如 access_denied）；绝不包含授权码。 */
    public String providerError() {
        return providerError;
    }
}

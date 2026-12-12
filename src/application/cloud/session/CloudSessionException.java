package application.cloud.session;

import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;

/** 会话层错误（未登录、令牌过期等）。 */
public final class CloudSessionException extends CloudAuthException {

    public CloudSessionException(CloudAuthErrorCode code, String message) {
        super(code, message);
    }

    public CloudSessionException(CloudAuthErrorCode code, String message, Throwable cause) {
        super(code, message, cause);
    }
}

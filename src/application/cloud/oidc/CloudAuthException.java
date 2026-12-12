package application.cloud.oidc;

/**
 * 云认证/会话异常基类。
 *
 * <p>安全约束：异常 message 只允许包含错误类别、HTTP 状态码、端点名称等非敏感信息；
 * 绝不允许拼接 access_token/refresh_token/id_token/code/code_verifier/state/nonce。
 * 调用方可以安全地把 {@link #code()} 写入日志或展示给用户。</p>
 */
public class CloudAuthException extends RuntimeException {

    private final CloudAuthErrorCode code;

    public CloudAuthException(CloudAuthErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public CloudAuthException(CloudAuthErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public CloudAuthErrorCode code() {
        return code;
    }
}

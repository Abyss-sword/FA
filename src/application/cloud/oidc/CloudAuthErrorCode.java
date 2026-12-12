package application.cloud.oidc;

/**
 * 云认证/会话的稳定错误分类。
 *
 * <p>该枚举用于 UI 状态展示与测试断言；不得把令牌、授权码、state、nonce 等敏感值写入
 * 异常信息或日志。错误码只描述类别，不描述具体的服务端文本。</p>
 */
public enum CloudAuthErrorCode {
    /** OIDC/云配置缺失或非法。 */
    CONFIGURATION_INVALID,
    /** discovery/JWKS 文档不可用或不符合契约。 */
    DISCOVERY_FAILED,
    /** 网络连接失败、超时以外的传输层错误。 */
    NETWORK,
    /** 本地等待/远端调用超时。 */
    TIMEOUT,
    /** 用户或会话取消了授权流程。 */
    CANCELLED,
    /** 系统浏览器不可用（headless/Desktop 不受支持）。 */
    BROWSER_UNAVAILABLE,
    /** loopback 回调端口无法绑定。 */
    PORT_UNAVAILABLE,
    /** IdP 返回 error（例如 access_denied）。 */
    AUTHORIZATION_DENIED,
    /** 回调 state 不匹配（被忽略，不完成登录）。 */
    STATE_MISMATCH,
    /** 回调缺少 code 或格式非法。 */
    INVALID_CALLBACK,
    /** 服务端返回了无法解析的 JSON/字段。 */
    INVALID_RESPONSE,
    /** token 端点返回错误。 */
    TOKEN_ENDPOINT_ERROR,
    /** refresh_token 已失效，必须重新登录。 */
    INVALID_GRANT,
    /** JWT 校验失败（签名/iss/aud/exp/nonce/alg/kid 等）。 */
    JWT_INVALID,
    /** 当前没有可用的云会话。 */
    NOT_AUTHENTICATED,
    /** 访问令牌已过期且无法刷新。 */
    TOKEN_EXPIRED,
    /** 刷新失败但属于可重试的服务端错误。 */
    REFRESH_FAILED,
    /** 云服务/IdP 暂时不可用（5xx、连接失败等）。 */
    SERVICE_UNAVAILABLE,
    /** 本地安全凭据存储不可用（禁止回退明文）。 */
    TOKEN_STORE_UNAVAILABLE
}

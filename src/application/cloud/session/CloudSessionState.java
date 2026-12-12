package application.cloud.session;

/**
 * 云会话状态。
 *
 * <ul>
 *   <li>{@code LOCAL}：没有云会话，纯本地可用。</li>
 *   <li>{@code AUTHENTICATED}：持有有效 access token，可访问 Cloud API。</li>
 *   <li>{@code OFFLINE_SESSION}：本地仍有令牌/会话，但当前无法验证或连接到 IdP；
 *       本地功能不受影响，恢复网络后重试。</li>
 *   <li>{@code EXPIRED}：refresh_token 失效或令牌损坏，必须重新登录。</li>
 *   <li>{@code SERVICE_UNAVAILABLE}：云端/IdP 返回 5xx 或网络故障导致刷新失败；
 *       本地不阻塞，稍后重试。</li>
 * </ul>
 */
public enum CloudSessionState {
    LOCAL,
    AUTHENTICATED,
    OFFLINE_SESSION,
    EXPIRED,
    SERVICE_UNAVAILABLE
}

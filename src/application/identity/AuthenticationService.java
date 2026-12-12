package application.identity;

import java.util.Optional;

/**
 * 认证服务抽象。
 *
 * <p>本阶段只提供 {@link LocalAuthenticationService}：本机离线身份，不连接任何云端；
 * 真实 OIDC（外部浏览器 + Authorization Code + PKCE）由后续实现，禁止把本地模拟登录宣传为真实账号服务。</p>
 */
public interface AuthenticationService {

    /** 稳定提供方标识，例如 {@code local-dev}。 */
    String providerId();

    /** 是否由真实云端认证支撑；本阶段必须返回 false。 */
    boolean cloudBacked();

    /** 当前已登录账号；未登录返回 empty。 */
    Optional<AccountIdentity> currentAccount();

    /** 登录/创建本机身份。Cloud 实现必须先完成 OIDC 授权码 + PKCE 交换。 */
    AccountIdentity signIn(SignInRequest request);

    /** 退出登录；不删除本地数据，也不解除工作区绑定。 */
    void signOut();

    /** 登录请求：本机身份只使用 displayName；email/subject/issuer 预留给云实现。 */
    record SignInRequest(String displayName, String email, String externalSubject, String issuer) {
    }
}
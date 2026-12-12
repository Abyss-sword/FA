package application.identity;

import java.util.Optional;

/**
 * 本机离线身份（开发/本地环境）：账号只写入本地 identity.db，不建立任何网络连接。
 *
 * <p>UI 必须明确标注「本地账号 / 开发环境认证，未接入云端」，不得显示为真实云端登录。</p>
 *
 * <p>安全语义：本地空间<b>不支持密码认证</b>（{@link #passwordAuthenticationSupported()} 恒为 false），
 * 不接受也不保存任何密码；身份只靠本机账号记录 + 工作区绑定。真实密码/Passkey/OIDC 认证必须由后续
 * 云认证链路（外部浏览器 + Authorization Code + PKCE）提供，不能在本机本地模式里伪造。</p>
 */
public final class LocalAuthenticationService implements AuthenticationService {

    public static final String PROVIDER_ID = "local-dev";

    private final WorkspaceRegistry registry;
    private volatile AccountIdentity current;

    public LocalAuthenticationService(WorkspaceRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("WorkspaceRegistry 不能为 null");
        }
        this.registry = registry;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public boolean cloudBacked() {
        return false;
    }

    /** 本地空间明确不支持密码认证：没有密码输入、校验或持久化路径。 */
    public boolean passwordAuthenticationSupported() {
        return false;
    }

    @Override
    public Optional<AccountIdentity> currentAccount() {
        return Optional.ofNullable(current);
    }

    @Override
    public AccountIdentity signIn(SignInRequest request) {
        String name = request == null || request.displayName() == null
                || request.displayName().isBlank() ? "本机用户" : request.displayName().trim();
        AccountIdentity account = registry.createLocalAccount(name);
        current = account;
        registry.touchAccountLogin(account.id());
        registry.setActiveAccount(account.id());
        return account;
    }

    @Override
    public void signOut() {
        current = null;
        registry.clearActiveAccount();
    }

    /** 恢复已存在账号的会话（用于本地账号入口；不产生云端请求）。 */
    public AccountIdentity resume(AccountIdentity account) {
        if (account == null || !account.local()) {
            throw new IllegalArgumentException("只支持本地账号");
        }
        AccountIdentity restored = registry.findAccount(account.id())
                .orElseThrow(() -> new IllegalArgumentException("本地账号不存在：" + account.id()));
        current = restored;
        registry.touchAccountLogin(restored.id());
        registry.setActiveAccount(restored.id());
        return current;
    }
}
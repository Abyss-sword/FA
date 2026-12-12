package application.identity;

import java.util.List;

/**
 * 账号-工作区显式绑定。
 *
 * <p>绑定只写本地 identity.db；不触发上传、同步或云端注册。注册云账号后仍需用户显式确认
 * 才可绑定既有本地工作区；本阶段没有任何自动上传路径。</p>
 *
 * <p><b>边界（3.4-C A）</b>：本服务只处理 LOCAL 账号的显式绑定/解绑（账号中心本地账号页）。
 * CLOUD 账号的绑定、解绑与归属转移必须走
 * {@code application.cloud.session.CloudAccountCoordinator} 的显式 API
 * （{@code bindWorkspaceToAccount}/{@code unbindWorkspaceAccount}/{@code transferWorkspaceOwnership}），
 * 由 identity.db 单事务保证“一个工作区最多一个 CLOUD owner”并同事务写审计；
 * 本服务不提供任何会改变云归属的路径。</p>
 */
public final class AccountBindingService {

    private final WorkspaceRegistry registry;

    public AccountBindingService(WorkspaceRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("WorkspaceRegistry 不能为 null");
        }
        this.registry = registry;
    }

    /** 显式绑定；重复绑定幂等。返回绑定后的账号-工作区列表。 */
    public List<LocalWorkspace> bind(AccountIdentity account, LocalWorkspace workspace) {
        if (account == null || workspace == null) {
            throw new IllegalArgumentException("账号和工作区不能为空");
        }
        AccountIdentity storedAccount = registry.findAccount(account.id())
                .orElseThrow(() -> new IllegalArgumentException("账号不存在：" + account.id()));
        if (storedAccount.cloud()) {
            throw new IllegalArgumentException(
                    "云账号绑定必须通过 CloudAccountCoordinator.bindWorkspaceToAccount 显式确认");
        }
        LocalWorkspace storedWorkspace = registry.findWorkspace(workspace.id())
                .orElseThrow(() -> new IllegalArgumentException("工作区不存在：" + workspace.id()));
        if (!storedWorkspace.verified()) {
            throw new IllegalArgumentException("工作区尚未通过校验（state=" + storedWorkspace.state()
                    + "），不能绑定：" + storedWorkspace.id());
        }
        registry.bind(storedAccount.id(), storedWorkspace.id(), "OWNER");
        if (storedAccount.local()) {
            // 记录当前本地账号，重启激活该工作区时可用于恢复 WorkspaceContext.account。
            registry.setActiveAccount(storedAccount.id());
        }
        return registry.listWorkspacesForAccount(storedAccount.id());
    }

    /**
     * 解除绑定；不删除工作区，也不删除本地业务数据。
     *
     * <p>若解绑的是当前本地账号（identity_meta.active_account_id），同步清理该指针；
     * 若运行上下文正停在该工作区且账号就是被解绑账号，也把上下文账号清空，避免继续以已解绑身份运行。</p>
     */
    public void unbind(String accountId, String workspaceId) {
        registry.findAccount(accountId)
                .filter(AccountIdentity::cloud)
                .ifPresent(account -> {
                    throw new IllegalArgumentException(
                            "云账号解绑必须通过 CloudAccountCoordinator.unbindWorkspaceAccount 执行");
                });
        registry.unbind(accountId, workspaceId);
        boolean activeAccountUnbound = registry.activeAccountId()
                .map(accountId::equals)
                .orElse(false);
        if (activeAccountUnbound) {
            registry.clearActiveAccount();
        }
        WorkspaceContext context = WorkspaceContext.current();
        if (context != null && context.workspace() != null && context.account() != null
                && workspaceId != null && workspaceId.equals(context.workspace().id())
                && accountId != null && accountId.equals(context.account().id())) {
            WorkspaceContext.setCurrent(new WorkspaceContext(context.workspace(), null,
                    context.rootDir(), WorkspaceContext.MODE_LOCAL));
        }
    }

    public List<LocalWorkspace> workspacesFor(AccountIdentity account) {
        return account == null ? List.of() : registry.listWorkspacesForAccount(account.id());
    }

    public List<AccountIdentity> accountsFor(LocalWorkspace workspace) {
        return workspace == null ? List.of() : registry.listAccountsForWorkspace(workspace.id());
    }

    /** 本阶段不存在自动上传；保留显式契约供后续云同步阶段实现。 */
    public boolean automaticUploadEnabled() {
        return false;
    }
}
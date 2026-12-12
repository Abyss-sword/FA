package application.cloud.session;

import application.cloud.CloudTokenStore;
import application.cloud.api.CloudAccount;
import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiError;
import application.cloud.api.CloudApiResult;
import application.cloud.api.CloudDevice;
import application.cloud.api.CloudEntitlement;
import application.cloud.api.CloudWorkspace;
import application.cloud.oidc.AccountKeys;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.BrowserLauncher;
import application.cloud.oidc.CloudAuthException;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceRegistry;
import storage.Database;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * 云账号协调器：把 CloudSessionManager（OIDC 会话）与 WorkspaceRegistry（本地身份/工作区）
 * 编排成账号中心可直接使用的业务入口。
 *
 * <p>职责边界：</p>
 * <ul>
 *   <li>登录/恢复/刷新/登出只调用 {@link CloudSessionManager}；令牌只经过 CloudTokenStore，
 *       本类任何时候都不读取、不返回、不打印 access/refresh/id token 明文；</li>
 *   <li>云账号键使用 {@link AccountKeys#derive(String, String)} 由 issuer+subject 派生，
 *       恢复会话不依赖 identity.db 中的任何明文令牌；</li>
 *   <li><b>登录、绑定、切换与归属转移分离</b>：{@link #signInForWorkspace} 只认证，
 *       不写/删任何工作区归属；{@link #bindWorkspaceToAccount} 仅在用户显式确认后绑定，
 *       已绑定他人时返回稳定错误且绝不自动解绑；{@link #transferWorkspaceOwnership} 是唯一
 *       会改变已存在工作区归属的入口；</li>
 *   <li>本地 CLOUD {@link AccountIdentity} 与工作区的绑定只写 identity.db；
 *       云工作区映射通过 Cloud API 按 clientWorkspaceId == 本地 workspace.id() 匹配，不新增本地表；</li>
 *   <li>所有云 API 失败都映射为 {@link Result} 状态返回，不向本地业务主流程抛异常；
 *       本地功能永远不依赖云可用性。</li>
 * </ul>
 *
 * <p>线程模型：snapshot/查询方法只读内存与本地身份库，可在 FX 线程调用；signIn/restore/refresh/
 * signOut/bind 等可能访问网络的方法必须放到后台线程（UI 使用 JavaFX Task，启动编排可调用
 * {@link #restoreForWorkspaceAsync(LocalWorkspace)}）。</p>
 */
public final class CloudAccountCoordinator {

    /** 没有 OIDC/云配置：本地模式，云入口不可用。 */
    public static final String CODE_CLOUD_NOT_CONFIGURED = "CLOUD_NOT_CONFIGURED";
    /** 需要工作区才能执行的云操作。 */
    public static final String CODE_WORKSPACE_REQUIRED = "WORKSPACE_REQUIRED";
    /** 工作区尚未通过完整性校验（PROVISIONING/MIGRATING/FAILED/ARCHIVED）。 */
    public static final String CODE_WORKSPACE_NOT_VERIFIED = "WORKSPACE_NOT_VERIFIED";
    /** 工作区已绑定其他云账号；显式绑定不会自动解绑，必须走归属转移。 */
    public static final String CODE_WORKSPACE_BOUND_TO_OTHER = "WORKSPACE_BOUND_TO_OTHER";
    /** 绑定/转移等修改归属的操作缺少用户显式确认。 */
    public static final String CODE_CONFIRMATION_REQUIRED = "CONFIRMATION_REQUIRED";
    /** 目标工作区不存在。 */
    public static final String CODE_WORKSPACE_NOT_FOUND = "WORKSPACE_NOT_FOUND";
    /** 目标云账号不存在。 */
    public static final String CODE_ACCOUNT_NOT_FOUND = "ACCOUNT_NOT_FOUND";
    /** 目标账号不是 CLOUD 账号，不能绑定工作区。 */
    public static final String CODE_ACCOUNT_NOT_CLOUD = "ACCOUNT_NOT_CLOUD";
    /** 并发写事务争用；失败方未改归属，可刷新后重试。 */
    public static final String CODE_CONCURRENT_BINDING_CONFLICT = "CONCURRENT_BINDING_CONFLICT";
    /** 当前没有云会话（未登录或已登出）。 */
    public static final String CODE_NOT_AUTHENTICATED = "NOT_AUTHENTICATED";
    /** 有刷新令牌但已经过期，需要重新登录。 */
    public static final String CODE_SESSION_EXPIRED = "SESSION_EXPIRED";
    /** 当前工作区没有绑定任何云账号。 */
    public static final String CODE_NOT_BOUND = "NOT_BOUND";
    /** 当前工作区绑定了多个云账号，无法自动选择恢复目标。 */
    public static final String CODE_AMBIGUOUS_CLOUD_ACCOUNT = "AMBIGUOUS_CLOUD_ACCOUNT";
    /** 云账号记录缺少 issuer/subject，无法派生账号键。 */
    public static final String CODE_ACCOUNT_KEY_UNAVAILABLE = "ACCOUNT_KEY_UNAVAILABLE";
    /** 云工作区尚未在云端登记/绑定。 */
    public static final String CODE_CLOUD_WORKSPACE_NOT_BOUND = "CLOUD_WORKSPACE_NOT_BOUND";
    /** 本地身份库操作失败（账号/绑定/事件）。 */
    public static final String CODE_IDENTITY_ERROR = "IDENTITY_ERROR";
    /** 参数非法（空显示名等）。 */
    public static final String CODE_INVALID_ARGUMENT = "INVALID_ARGUMENT";
    /** 未预期的运行时失败（已捕获，不向调用方抛出）。 */
    public static final String CODE_CLOUD_ERROR = "CLOUD_ERROR";
    /** 本机没有可用的云会话令牌。 */
    public static final String CODE_TOKENS_MISSING = "TOKENS_MISSING";

    /** 本地 CLOUD 账号与工作区的绑定状态（只描述 identity.db 的绑定，与云端工作区映射分开）。 */
    public enum BindingState {
        /** 当前工作区没有绑定云账号。 */
        NOT_BOUND,
        /** 当前工作区恰好绑定了一个云账号。 */
        BOUND,
        /** 当前工作区绑定了多个云账号，恢复需要用户先解除多余绑定。 */
        AMBIGUOUS,
        /** 读取本地身份库失败。 */
        ERROR
    }

    /** 恢复结果分类；快照里的 sessionState 提供更细的云会话状态。 */
    public enum RestoreStatus {
        /** 没有 OIDC 配置，本地模式。 */
        NOT_CONFIGURED,
        /** 没有绑定、绑定不唯一，或本机没有令牌：保持本地可用。 */
        LOCAL_ONLY,
        /** 已按唯一绑定执行 session.restore（sessionState 可能是 EXPIRED/OFFLINE）。 */
        RESTORED,
        /** 绑定了多个云账号，未执行恢复。 */
        AMBIGUOUS,
        /** 本地身份库/账号键派生失败。 */
        FAILED
    }

    /** 云工作区业务字段投影（不含 CloudWorkspace.raw 原始响应）。 */
    public record CloudWorkspaceBinding(String workspaceId, String clientWorkspaceId, String displayName,
                                        long schemaVersion, String state, String role,
                                        String createdAt, String updatedAt) {

        static CloudWorkspaceBinding from(CloudWorkspace workspace) {
            return new CloudWorkspaceBinding(workspace.id(), workspace.clientWorkspaceId(),
                    workspace.displayName(), workspace.schemaVersion(), workspace.state(),
                    workspace.role(), workspace.createdAt(), workspace.updatedAt());
        }
    }

    /**
     * 工作区已绑定云账号的非敏感摘要：只含账号 id、脱敏显示名/邮箱、issuer 与是否当前会话账号。
     * 不含 subject 原文、令牌或完整邮箱；用于 UI 在“登录 ≠ 绑定”时向用户显式展示与确认。
     */
    public record BoundAccountView(String accountId, String maskedDisplayName, String maskedEmail,
                                   String issuer, boolean currentSessionAccount) {

        public BoundAccountView {
            Objects.requireNonNull(accountId, "accountId");
        }
    }

    /**
     * 账号中心使用的非敏感快照：只含状态、issuer、脱敏邮箱、显示名、账号键哈希与业务字段；
     * 不含任何令牌、subject 原文或云端 raw 响应。
     *
     * <p>{@link #boundAccounts()} 是工作区当前绑定的云账号摘要（可能为空/一条/多条），
     * 让 UI 在登录后先展示“这个工作区属于谁”，再由用户显式选择绑定或转移；快照本身
     * 不改变任何归属。</p>
     */
    public record CloudAccountSnapshot(boolean configured,
                                       CloudSessionState sessionState,
                                       BindingState bindingState,
                                       boolean signedIn,
                                       String issuer,
                                       String maskedEmail,
                                       String displayName,
                                       String accountKey,
                                       String accountId,
                                       long expiresAtEpochSeconds,
                                       boolean hasRefreshToken,
                                       String sessionErrorCode,
                                       int boundCloudAccountCount,
                                       String bindingErrorCode,
                                       CloudWorkspaceBinding workspaceBinding,
                                       String workspaceBindingErrorCode,
                                       List<BoundAccountView> boundAccounts) {

        public CloudAccountSnapshot {
            Objects.requireNonNull(sessionState, "sessionState");
            Objects.requireNonNull(bindingState, "bindingState");
            boundAccounts = boundAccounts == null ? List.of() : List.copyOf(boundAccounts);
        }

        /** 是否已建立可用的本地云会话（离线/服务不可用时仍保留）。 */
        public boolean signedIn() {
            return signedIn;
        }

        /** 唯一绑定时返回绑定账号摘要；未绑定或多重绑定时返回 null。 */
        public BoundAccountView boundAccount() {
            return bindingState == BindingState.BOUND && boundAccounts.size() == 1
                    ? boundAccounts.get(0) : null;
        }

        /** 绑定账号是否就是当前登录账号；未登录/未绑定/多绑定时为 false。 */
        public boolean boundAccountMatchesSession() {
            BoundAccountView account = boundAccount();
            return account != null && account.currentSessionAccount();
        }

        @Override
        public String toString() {
            return "CloudAccountSnapshot{configured=" + configured + ", sessionState=" + sessionState
                    + ", bindingState=" + bindingState + ", signedIn=" + signedIn
                    + ", issuer=" + issuer + ", email=" + (maskedEmail == null ? "none" : "masked")
                    + ", accountKey=" + accountKey + ", boundAccounts=" + boundCloudAccountCount
                    + ", workspaceBinding=" + (workspaceBinding == null ? "none" : "bound")
                    + ", sessionErrorCode=" + sessionErrorCode + "}";
        }
    }

    /** 恢复结果：status + 最新快照 + 非敏感错误/提示码。 */
    public record RestoreOutcome(RestoreStatus status, CloudAccountSnapshot snapshot, String code) {

        public boolean restored() {
            return status == RestoreStatus.RESTORED;
        }
    }

    /**
     * 云操作结果：成功携带值；失败携带稳定错误码与安全文案（不含令牌）。
     *
     * <p>{@link #owner()} 仅在 {@link #CODE_WORKSPACE_BOUND_TO_OTHER} 等归属冲突时非空，
     * 是阻止操作的现 owner 脱敏摘要（账号 id + 脱敏显示名/邮箱），供 UI 展示后再由用户
     * 决定是否调用 {@link #transferWorkspaceOwnership}；其它失败为 null。</p>
     */
    public record Result<T>(boolean success, T value, String code, String message,
                            BoundAccountView owner) {

        public static <T> Result<T> success(T value) {
            return new Result<>(true, value, null, null, null);
        }

        public static <T> Result<T> success(T value, String code) {
            return new Result<>(true, value, code, null, null);
        }

        public static <T> Result<T> failure(String code, String message) {
            return new Result<>(false, null, code, message, null);
        }

        public static <T> Result<T> failure(String code, String message, BoundAccountView owner) {
            return new Result<>(false, null, code, message, owner);
        }

        public boolean isSuccess() {
            return success;
        }

        public boolean isFailure() {
            return !success;
        }
    }

    private final WorkspaceRegistry registry;
    private final CloudSessionManager session;
    private final CloudTokenStore tokenStore;
    private final Object stateLock = new Object();
    private final Map<String, CloudWorkspace> workspaceBindings = new LinkedHashMap<>();
    private final Map<String, String> workspaceBindingErrors = new LinkedHashMap<>();
    private final ExecutorService restoreExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "fa-cloud-restore");
        thread.setDaemon(true);
        return thread;
    });
    private volatile CloudApiClient cachedApiClient;
    private String currentAccountId;
    /** 已成功登记本机设备的云工作区 id；用于避免每个工作区请求重复登记。 */
    private final Set<String> registeredDeviceWorkspaces = ConcurrentHashMap.newKeySet();

    /** 生产/测试构造：session 内部已持有 CloudTokenStore，tokenStore 仅用于能力探测/兼容。 */
    public CloudAccountCoordinator(WorkspaceRegistry registry, CloudSessionManager session) {
        this(registry, session, null);
    }

    /**
     * @param registry  本地身份/工作区注册表，不能为空
     * @param session   云会话管理器；允许为 null（等价纯本地模式）
     * @param tokenStore 可选的令牌存储（用于报告安全存储是否可用），允许为 null
     */
    public CloudAccountCoordinator(WorkspaceRegistry registry, CloudSessionManager session,
                                   CloudTokenStore tokenStore) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.session = session;
        this.tokenStore = tokenStore;
    }

    // ------------------------------------------------------------------ 配置

    /** 是否配置了 OIDC/Cloud API；false 时保持纯本地模式，所有云操作返回 CLOUD_NOT_CONFIGURED。 */
    public boolean isConfigured() {
        return session != null && session.isConfigured();
    }

    public Result<String> exportAccountMetadata() { return callApi(CloudApiClient::exportAccountMetadata); }
    public Result<String> deleteCloudAccount() {
        Result<String> result=callApi(CloudApiClient::deleteCloudAccount);
        if(result.isSuccess() && session!=null) session.signOut();
        return result;
    }
    public Result<String> logoutAllSessions() {
        Result<String> result=callApi(CloudApiClient::logoutAllSessions);
        if(result.isSuccess() && session!=null) session.signOut();
        return result;
    }
    public void logoutSso() { if(session!=null) session.signOut(true); }

    /** 本机安全凭据存储是否可用；无独立 tokenStore 时按 session 配置推断。 */
    public boolean tokenStoreAvailable() {
        return tokenStore == null || tokenStore.available();
    }

    /** 取消进行中的系统浏览器登录（UI 取消按钮/关闭对话框）。 */
    public void cancelSignIn() {
        if (session != null) {
            session.cancelSignIn();
        }
    }

    // ------------------------------------------------------------- 快照/状态

    /** 只读快照，不发起网络请求；可在 FX 线程调用。 */
    public CloudAccountSnapshot snapshot(LocalWorkspace workspace) {
        CloudSessionSnapshot sessionSnapshot = sessionSnapshot();
        BindingState bindingState = BindingState.NOT_BOUND;
        String bindingErrorCode = null;
        List<AccountIdentity> boundAccounts = List.of();
        try {
            boundAccounts = cloudAccountsFor(workspace);
            bindingState = boundAccounts.isEmpty() ? BindingState.NOT_BOUND
                    : boundAccounts.size() == 1 ? BindingState.BOUND : BindingState.AMBIGUOUS;
            if (bindingState == BindingState.AMBIGUOUS) {
                bindingErrorCode = CODE_AMBIGUOUS_CLOUD_ACCOUNT;
            }
        } catch (RuntimeException failure) {
            bindingState = BindingState.ERROR;
            bindingErrorCode = CODE_IDENTITY_ERROR;
        }
        AccountIdentity currentAccount = resolveCurrentAccount(sessionSnapshot, boundAccounts);
        CloudWorkspaceBinding workspaceBinding = null;
        String workspaceBindingErrorCode = null;
        if (workspace != null) {
            synchronized (stateLock) {
                CloudWorkspace cached = workspaceBindings.get(workspace.id());
                if (cached != null) {
                    workspaceBinding = CloudWorkspaceBinding.from(cached);
                }
                workspaceBindingErrorCode = workspaceBindingErrors.get(workspace.id());
            }
        }
        boolean signedIn = sessionSnapshot.state() == CloudSessionState.AUTHENTICATED
                || sessionSnapshot.state() == CloudSessionState.OFFLINE_SESSION
                || sessionSnapshot.state() == CloudSessionState.SERVICE_UNAVAILABLE;
        String accountId = currentAccount != null ? currentAccount.id() : currentAccountId();
        List<BoundAccountView> boundAccountViews = new ArrayList<>();
        for (AccountIdentity account : boundAccounts) {
            boundAccountViews.add(boundAccountView(account, sessionSnapshot));
        }
        return new CloudAccountSnapshot(
                isConfigured(),
                sessionSnapshot.state(),
                bindingState,
                signedIn,
                sessionSnapshot.issuer(),
                maskEmail(sessionSnapshot.email()),
                sessionSnapshot.displayName(),
                sessionSnapshot.accountKey(),
                accountId,
                sessionSnapshot.expiresAtEpochSeconds(),
                sessionSnapshot.hasRefreshToken(),
                sessionSnapshot.lastErrorCode(),
                boundAccounts.size(),
                bindingErrorCode,
                workspaceBinding,
                workspaceBindingErrorCode,
                boundAccountViews);
    }

    /** 显示名脱敏：只保留首字符（用于向另一个登录账号展示现 owner），空值返回空串。 */
    public static String maskDisplayName(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            return "";
        }
        return displayName.trim().substring(0, 1) + "***";
    }

    /** 绑定账号摘要（脱敏）；不暴露 subject、令牌或原始邮箱。 */
    private BoundAccountView boundAccountView(AccountIdentity account,
                                              CloudSessionSnapshot sessionSnapshot) {
        if (account == null) {
            return null;
        }
        boolean currentSessionAccount = sessionSnapshot != null
                && equalsTrim(account.issuer(), sessionSnapshot.issuer())
                && equalsTrim(account.externalSubject(), sessionSnapshot.subject());
        return new BoundAccountView(account.id(), maskDisplayName(account.displayName()),
                maskEmail(account.email()), account.issuer(), currentSessionAccount);
    }

    /** 邮箱脱敏：保留首字符与域名，其余用 *** 代替；空值返回空串。 */
    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "";
        }
        String value = email.trim();
        int at = value.indexOf('@');
        if (at <= 0) {
            return value.substring(0, 1) + "***";
        }
        String local = value.substring(0, at);
        String domain = value.substring(at + 1);
        String prefix = local.isEmpty() ? "*" : local.substring(0, 1);
        return prefix + "***@" + domain;
    }

    // ------------------------------------------------------------- 登录/恢复

    /**
     * 系统浏览器登录（Authorization Code + PKCE），成功后只建立云会话并查找/创建本地 CLOUD 账号记录。
     *
     * <p><b>只认证，不绑定</b>：本方法不写、不删 {@code account_workspace_binding}，不解绑旧账号，
     * 也不改变任何工作区归属。登录后 UI 应先读取 {@link #snapshot(LocalWorkspace)} 的
     * {@code bindingState} / {@link CloudAccountSnapshot#boundAccounts()} 向用户展示现状，
     * 再由用户显式选择 {@link #bindWorkspaceToAccount(LocalWorkspace, boolean)}（未绑定/同账号）
     * 或 {@link #transferWorkspaceOwnership(LocalWorkspace, boolean)}（已属于其他账号）。</p>
     *
     * <p>方法名保留以兼容旧调用；{@code workspace} 仅用于返回快照与审计上下文。阻塞直到浏览器
     * 流程结束；UI 必须放到后台线程。失败返回稳定错误码，不抛异常。</p>
     */
    public Result<CloudAccountSnapshot> signInForWorkspace(LocalWorkspace workspace) {
        return signInForWorkspace(workspace, null);
    }

    /**
     * 登录入口（可注入浏览器实现）：e2e 用 ScriptedBrowser 时调用此重载，生产/UI 使用无参重载。
     *
     * <p>语义同 {@link #signInForWorkspace(LocalWorkspace)}：只认证，不改工作区归属。</p>
     */
    public Result<CloudAccountSnapshot> signInForWorkspace(LocalWorkspace workspace,
                                                           BrowserLauncher browserLauncher) {
        if (!isConfigured()) {
            return Result.failure(CODE_CLOUD_NOT_CONFIGURED, "本地模式，云服务未连接");
        }
        if (workspace != null && !workspace.verified()) {
            return Result.failure(CODE_WORKSPACE_NOT_VERIFIED, "工作区尚未通过校验，不能执行云登录");
        }
        try {
            AuthorizationResult authorization = browserLauncher == null
                    ? session.signIn() : session.signIn(browserLauncher);
            AccountIdentity account = findOrCreateCloudAccount(authorization.issuer(),
                    authorization.subject(), authorization.email(), authorization.displayName());
            // 登录时间属于认证簿记，不属于工作区归属；绑定/解绑/转移完全不在这里发生。
            registry.touchAccountLogin(account.id());
            synchronized (stateLock) {
                currentAccountId = account.id();
                if (workspace != null) {
                    // 只清理由上一个账号会话缓存的“云端工作区映射”，不动本地归属。
                    workspaceBindings.remove(workspace.id());
                    workspaceBindingErrors.remove(workspace.id());
                }
            }
            registry.logEvent("CLOUD_SIGN_IN", account.id(),
                    workspace == null ? null : workspace.id(), "auth_only");
            return Result.success(snapshot(workspace));
        } catch (CloudAuthException failure) {
            return Result.failure(failure.code().name(), "云登录未完成：" + failure.code().name());
        } catch (RuntimeException failure) {
            return Result.failure(CODE_IDENTITY_ERROR, "本地身份库操作失败，云登录未完成");
        }
    }

    /**
     * 按工作区唯一绑定的 CLOUD 账号恢复会话（AccountKeys → session.restore）。
     * 0 个绑定保持 LOCAL_ONLY；多于 1 个返回 AMBIGUOUS；不删除任何本地/云端数据。
     *
     * <p>可能访问 IdP（发现/JWKS/刷新），阻塞；启动编排请使用异步入口。</p>
     */
    public RestoreOutcome restoreForWorkspace(LocalWorkspace workspace) {
        if (!isConfigured()) {
            return new RestoreOutcome(RestoreStatus.NOT_CONFIGURED, snapshot(workspace),
                    CODE_CLOUD_NOT_CONFIGURED);
        }
        if (workspace == null) {
            return new RestoreOutcome(RestoreStatus.LOCAL_ONLY, snapshot(null),
                    CODE_WORKSPACE_REQUIRED);
        }
        List<AccountIdentity> accounts;
        try {
            accounts = cloudAccountsFor(workspace);
        } catch (RuntimeException failure) {
            return new RestoreOutcome(RestoreStatus.FAILED, snapshot(workspace), CODE_IDENTITY_ERROR);
        }
        if (accounts.isEmpty()) {
            synchronized (stateLock) {
                currentAccountId = null;
            }
            return new RestoreOutcome(RestoreStatus.LOCAL_ONLY, snapshot(workspace), CODE_NOT_BOUND);
        }
        if (accounts.size() > 1) {
            return new RestoreOutcome(RestoreStatus.AMBIGUOUS, snapshot(workspace),
                    CODE_AMBIGUOUS_CLOUD_ACCOUNT);
        }
        AccountIdentity account = accounts.get(0);
        String accountKey;
        try {
            accountKey = AccountKeys.derive(account.issuer(), account.externalSubject());
        } catch (IllegalArgumentException invalid) {
            return new RestoreOutcome(RestoreStatus.FAILED, snapshot(workspace),
                    CODE_ACCOUNT_KEY_UNAVAILABLE);
        }
        try {
            session.restore(accountKey);
        } catch (RuntimeException failure) {
            return new RestoreOutcome(RestoreStatus.FAILED, snapshot(workspace), CODE_CLOUD_ERROR);
        }
        synchronized (stateLock) {
            currentAccountId = account.id();
        }
        CloudSessionState state = sessionSnapshot().state();
        RestoreStatus status = switch (state) {
            case LOCAL -> RestoreStatus.LOCAL_ONLY;
            case AUTHENTICATED, OFFLINE_SESSION, SERVICE_UNAVAILABLE, EXPIRED -> RestoreStatus.RESTORED;
        };
        String code = state == CloudSessionState.LOCAL ? CODE_TOKENS_MISSING
                : state == CloudSessionState.EXPIRED ? CODE_SESSION_EXPIRED : null;
        return new RestoreOutcome(status, snapshot(workspace), code);
    }

    /** 启动编排用：后台线程执行恢复，避免阻塞 UI/主流程。 */
    public CompletableFuture<RestoreOutcome> restoreForWorkspaceAsync(LocalWorkspace workspace) {
        return CompletableFuture.supplyAsync(() -> restoreForWorkspace(workspace), restoreExecutor);
    }

    /** 刷新云会话（必要时轮换 refresh_token）。阻塞；UI 放到后台线程。 */
    public Result<CloudAccountSnapshot> refreshSession(LocalWorkspace workspace) {
        String invalid = validateCloudOperation(null, false);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        try {
            session.refreshNow();
        } catch (CloudAuthException failure) {
            return Result.failure(failure.code().name(), "云会话刷新失败：" + failure.code().name());
        } catch (RuntimeException failure) {
            return Result.failure(CODE_CLOUD_ERROR, "云会话刷新失败");
        }
        return Result.success(snapshot(workspace));
    }

    /** 登出：撤销 refresh_token、删除本机令牌并回到 LOCAL；本地绑定保留以便下次登录恢复。 */
    public Result<CloudAccountSnapshot> signOut(LocalWorkspace workspace) {
        if (!isConfigured()) {
            return Result.failure(CODE_CLOUD_NOT_CONFIGURED, "本地模式，云服务未连接");
        }
        SignOutResult result;
        try {
            result = session.signOut(false);
        } catch (RuntimeException failure) {
            return Result.failure(CODE_CLOUD_ERROR, "云登出失败");
        }
        synchronized (stateLock) {
            currentAccountId = null;
            workspaceBindings.clear();
            workspaceBindingErrors.clear();
        }
        return Result.success(snapshot(workspace), result.errorCode());
    }

    // ------------------------------------------------------- 本地云账号绑定

    /** 当前工作区绑定的 CLOUD 账号列表（不访问网络）。 */
    public List<AccountIdentity> boundCloudAccounts(LocalWorkspace workspace) {
        try {
            return cloudAccountsFor(workspace);
        } catch (RuntimeException failure) {
            return List.of();
        }
    }

    /**
     * 显式把当前登录的云账号绑定到目标工作区；必须由用户确认后调用（{@code confirm=true}）。
     *
     * <p>未绑定 → 绑定；同一账号 → 幂等成功；已绑定其他账号 → 返回
     * {@link #CODE_WORKSPACE_BOUND_TO_OTHER}，并在 {@link Result#owner()} 携带现 owner 的
     * 脱敏摘要，<b>绝不自动解绑</b>；历史多重绑定 → {@link #CODE_AMBIGUOUS_CLOUD_ACCOUNT}。
     * 绑定与审计事件在 identity.db 单事务内完成（BEGIN IMMEDIATE + 事务内复查唯一 CLOUD owner），
     * 失败回滚且保留原归属。本方法不访问网络、不自动登记云工作区、不上传任何健康数据。</p>
     */
    public Result<CloudAccountSnapshot> bindWorkspaceToAccount(LocalWorkspace workspace, boolean confirm) {
        if (!confirm) {
            return Result.failure(CODE_CONFIRMATION_REQUIRED,
                    messageForCode(CODE_CONFIRMATION_REQUIRED));
        }
        String invalid = validateCloudOperation(workspace, true);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        CloudSessionSnapshot sessionSnapshot = sessionSnapshot();
        if (sessionSnapshot.issuer() == null || sessionSnapshot.subject() == null) {
            return Result.failure(CODE_NOT_AUTHENTICATED, messageForCode(CODE_NOT_AUTHENTICATED));
        }
        AccountIdentity account;
        try {
            account = findOrCreateCloudAccount(sessionSnapshot.issuer(), sessionSnapshot.subject(),
                    sessionSnapshot.email(), sessionSnapshot.displayName());
        } catch (RuntimeException failure) {
            return Result.failure(CODE_IDENTITY_ERROR, "本地身份库操作失败");
        }
        WorkspaceRegistry.CloudOwnershipOutcome outcome;
        try {
            outcome = registry.bindCloudAccountOwner(account.id(), workspace.id());
        } catch (RuntimeException failure) {
            return Result.failure(CODE_IDENTITY_ERROR, "本地身份库操作失败");
        }
        if (!outcome.success()) {
            return Result.failure(outcome.code(), messageForCode(outcome.code()),
                    boundAccountView(outcome.previousOwner(), sessionSnapshot));
        }
        synchronized (stateLock) {
            currentAccountId = account.id();
            workspaceBindings.remove(workspace.id());
            workspaceBindingErrors.remove(workspace.id());
        }
        return Result.success(snapshot(workspace));
    }

    /**
     * @deprecated 兼容旧 UI 的显式“绑定账号”按钮；等价于
     * {@link #bindWorkspaceToAccount(LocalWorkspace, boolean) bindWorkspaceToAccount(workspace, true)}。
     * 新代码必须调用新 API。登录流程不会调用本方法。
     */
    @Deprecated
    public Result<AccountIdentity> bindCurrentCloudAccount(LocalWorkspace workspace) {
        CloudSessionSnapshot sessionSnapshot = sessionSnapshot();
        Result<CloudAccountSnapshot> bound = bindWorkspaceToAccount(workspace, true);
        if (bound.isFailure()) {
            return Result.failure(bound.code(), bound.message(), bound.owner());
        }
        AccountIdentity account = findCloudAccount(sessionSnapshot.issuer(), sessionSnapshot.subject());
        return account == null
                ? Result.failure(CODE_IDENTITY_ERROR, "本地身份库操作失败")
                : Result.success(account);
    }

    /**
     * 显式解除当前云会话账号（无会话时取工作区唯一绑定账号）与目标工作区的本地云账号绑定。
     *
     * <p>必须 confirm=true；只影响目标工作区，不删除工作区/云端数据，不自动登出、不改变其它
     * 工作区归属。解绑与审计事件在 identity.db 单事务内完成。未绑定返回 {@link #CODE_NOT_BOUND}。</p>
     */
    public Result<CloudAccountSnapshot> unbindWorkspaceAccount(LocalWorkspace workspace, boolean confirm) {
        if (!confirm) {
            return Result.failure(CODE_CONFIRMATION_REQUIRED,
                    messageForCode(CODE_CONFIRMATION_REQUIRED));
        }
        if (workspace == null) {
            return Result.failure(CODE_WORKSPACE_REQUIRED, messageForCode(CODE_WORKSPACE_REQUIRED));
        }
        try {
            AccountIdentity account = resolveCurrentAccount(sessionSnapshot(),
                    cloudAccountsFor(workspace));
            if (account == null) {
                return Result.failure(CODE_NOT_BOUND, messageForCode(CODE_NOT_BOUND));
            }
            WorkspaceRegistry.CloudOwnershipOutcome outcome =
                    registry.unbindCloudAccountOwner(account.id(), workspace.id());
            if (!outcome.success()) {
                return Result.failure(outcome.code(), messageForCode(outcome.code()));
            }
            synchronized (stateLock) {
                if (account.id().equals(currentAccountId)) {
                    currentAccountId = null;
                }
            }
            return Result.success(snapshot(workspace));
        } catch (RuntimeException failure) {
            return Result.failure(CODE_IDENTITY_ERROR, "本地身份库操作失败");
        }
    }

    /** @deprecated 兼容旧 UI 的显式“解绑账号”按钮；等价于 confirm=true 的新 API。 */
    @Deprecated
    public Result<Void> unbindCurrentCloudAccount(LocalWorkspace workspace) {
        Result<CloudAccountSnapshot> result = unbindWorkspaceAccount(workspace, true);
        return result.isSuccess()
                ? Result.success(null)
                : Result.failure(result.code(), result.message(), result.owner());
    }

    /**
     * 独立的工作区归属转移：把目标工作区从当前 CLOUD owner 转移给当前登录账号。
     *
     * <p>必须由用户显式确认（{@code confirm=true}）；与登录、绑定、工作区切换完全分离。
     * 未绑定 → {@link #CODE_NOT_BOUND}；多重绑定 → {@link #CODE_AMBIGUOUS_CLOUD_ACCOUNT}；
     * 同账号 → 幂等成功。无法安全转移时返回稳定错误并保留原归属，不做半成品。
     * 转移与审计事件在 identity.db 单事务内完成（BEGIN IMMEDIATE + 事务内复查唯一 CLOUD owner）。
     * 本方法不访问网络、不自动登记云工作区、不上传任何健康数据；需要云端元数据时由调用方
     * 显式调用 {@link #bindWorkspace(LocalWorkspace)}。</p>
     */
    public Result<CloudAccountSnapshot> transferWorkspaceOwnership(LocalWorkspace workspace,
                                                                   boolean confirm) {
        if (!confirm) {
            return Result.failure(CODE_CONFIRMATION_REQUIRED,
                    messageForCode(CODE_CONFIRMATION_REQUIRED));
        }
        String invalid = validateCloudOperation(workspace, true);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        CloudSessionSnapshot sessionSnapshot = sessionSnapshot();
        if (sessionSnapshot.issuer() == null || sessionSnapshot.subject() == null) {
            return Result.failure(CODE_NOT_AUTHENTICATED, messageForCode(CODE_NOT_AUTHENTICATED));
        }
        AccountIdentity target;
        try {
            target = findOrCreateCloudAccount(sessionSnapshot.issuer(), sessionSnapshot.subject(),
                    sessionSnapshot.email(), sessionSnapshot.displayName());
        } catch (RuntimeException failure) {
            return Result.failure(CODE_IDENTITY_ERROR, "本地身份库操作失败");
        }
        WorkspaceRegistry.CloudOwnershipOutcome outcome;
        try {
            outcome = registry.transferCloudAccountOwnership(workspace.id(), target.id());
        } catch (RuntimeException failure) {
            return Result.failure(CODE_IDENTITY_ERROR, "本地身份库操作失败");
        }
        if (!outcome.success()) {
            return Result.failure(outcome.code(), messageForCode(outcome.code()),
                    boundAccountView(outcome.previousOwner(), sessionSnapshot));
        }
        synchronized (stateLock) {
            currentAccountId = target.id();
            workspaceBindings.remove(workspace.id());
            workspaceBindingErrors.remove(workspace.id());
        }
        return Result.success(snapshot(workspace));
    }

    // ------------------------------------------------------------- 云工作区

    /**
     * 登记/绑定当前本地工作区的云端映射：POST /v1/workspaces，clientWorkspaceId = workspace.id()。
     * 服务端幂等；重复调用返回同一云工作区。
     */
    public Result<CloudWorkspace> bindWorkspace(LocalWorkspace workspace) {
        String invalid = validateCloudOperation(workspace, true);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        Result<CloudWorkspace> result = callApi(client -> client.registerWorkspace(
                workspace.id(), workspace.displayName(), Database.SCHEMA_VERSION));
        if (result.isFailure()) {
            recordWorkspaceBindingError(workspace.id(), result.code());
            return result;
        }
        if (result.value() == null) {
            recordWorkspaceBindingError(workspace.id(), "INVALID_RESPONSE");
            return Result.failure("INVALID_RESPONSE", "云服务响应无法解析");
        }
        synchronized (stateLock) {
            workspaceBindings.put(workspace.id(), result.value());
            workspaceBindingErrors.remove(workspace.id());
        }
        registry.recordCloudOwnership(workspace.id(), currentAccountId(), result.value().id());
        return result;
    }

    /** 按 clientWorkspaceId == workspace.id() 从 /v1/workspaces 匹配云端绑定并缓存。 */
    public Result<CloudWorkspace> refreshWorkspaceBinding(LocalWorkspace workspace) {
        String invalid = validateCloudOperation(workspace, true);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        return resolveServerWorkspace(workspace, true);
    }

    /** 解除云端工作区绑定（软解绑）；未绑定时按幂等成功返回。 */
    public Result<Void> unbindWorkspace(LocalWorkspace workspace) {
        String invalid = validateCloudOperation(workspace, true);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        Result<CloudWorkspace> resolved = resolveServerWorkspace(workspace, false);
        if (resolved.isFailure()) {
            if (CODE_CLOUD_WORKSPACE_NOT_BOUND.equals(resolved.code())) {
                clearWorkspaceBinding(workspace.id());
                return Result.success(null, CODE_CLOUD_WORKSPACE_NOT_BOUND);
            }
            return Result.failure(resolved.code(), resolved.message());
        }
        Result<Void> registered = ensureLocalDeviceRegistered(workspace, resolved.value().id());
        if (registered.isFailure()) {
            return Result.failure(registered.code(), registered.message());
        }
        Result<Void> result = callWorkspaceApi(workspace,
                client -> client.unbindWorkspace(resolved.value().id()));
        if (result.isFailure()) {
            return result;
        }
        clearWorkspaceBinding(workspace.id());
        registry.logEvent("CLOUD_WORKSPACE_UNBIND", currentAccountId(), workspace.id(), null);
        return Result.success(null);
    }

    // ----------------------------------------------------------------- 设备

    /**
     * 本机稳定设备键：由工作区 id + 当前云账号派生（UUID 形式，非机密）。
     * 该键只作为 X-Device-Key 头发送；服务端从 JWT 取 account/sid，不把键当凭据。
     */
    public String deviceKeyFor(LocalWorkspace workspace) {
        // 稳定、非机密：同一机器 + 同一工作区恒定；与云账号/令牌无关，换账号不改变设备身份。
        String machine = System.getenv("COMPUTERNAME");
        if (machine == null || machine.isBlank()) {
            machine = System.getProperty("os.name", "unknown") + ":" + System.getProperty("user.name", "user");
        }
        return UUID.nameUUIDFromBytes(("fitnessanalyzer-desktop-device:" + machine)
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    public Result<List<CloudDevice>> listDevices(LocalWorkspace workspace) {
        Result<CloudWorkspace> resolved = requireResolvedWorkspace(workspace);
        if (resolved.isFailure()) {
            return Result.failure(resolved.code(), resolved.message());
        }
        Result<Void> registered = ensureLocalDeviceRegistered(workspace, resolved.value().id());
        if (registered.isFailure()) {
            return Result.failure(registered.code(), registered.message());
        }
        return callWorkspaceApi(workspace, client -> client.listDevices(resolved.value().id()));
    }

    /** 登记本机设备到当前云工作区（platform 默认 WINDOWS，name 为空使用默认名）。 */
    public Result<CloudDevice> registerLocalDevice(LocalWorkspace workspace, String name, String platform) {
        Result<CloudWorkspace> resolved = requireResolvedWorkspace(workspace);
        if (resolved.isFailure()) {
            return Result.failure(resolved.code(), resolved.message());
        }
        Result<CloudDevice> registered = registerLocalDeviceInternal(workspace,
                resolved.value().id(), name, platform);
        if (registered.isSuccess()) {
            registeredDeviceWorkspaces.add(workspace.id());
        }
        return registered;
    }

    public Result<Void> revokeDevice(LocalWorkspace workspace, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Result.failure(CODE_INVALID_ARGUMENT, messageForCode(CODE_INVALID_ARGUMENT));
        }
        Result<CloudWorkspace> resolved = requireResolvedWorkspace(workspace);
        if (resolved.isFailure()) {
            return Result.failure(resolved.code(), resolved.message());
        }
        return callWorkspaceApi(workspace, client -> client.revokeDevice(resolved.value().id(), deviceId));
    }

    private Result<Void> ensureLocalDeviceRegistered(LocalWorkspace workspace, String cloudWorkspaceId) {
        if (workspace == null || registeredDeviceWorkspaces.contains(workspace.id())) {
            return Result.success(null);
        }
        Result<CloudDevice> registered = registerLocalDeviceInternal(workspace, cloudWorkspaceId, null, null);
        if (registered.isFailure()) {
            return Result.failure(registered.code(), registered.message());
        }
        registeredDeviceWorkspaces.add(workspace.id());
        return Result.success(null);
    }

    private Result<CloudDevice> registerLocalDeviceInternal(LocalWorkspace workspace, String cloudWorkspaceId,
                                                            String name, String platform) {
        String deviceKey = deviceKeyFor(workspace);
        String deviceName = name == null || name.isBlank() ? "本机设备" : name.trim();
        String devicePlatform = platform == null || platform.isBlank() ? "WINDOWS"
                : platform.trim().toUpperCase(java.util.Locale.ROOT);
        return callApiWith(cachedApiClient().withDeviceKey(deviceKey),
                client -> client.registerDevice(cloudWorkspaceId, deviceKey, deviceName, devicePlatform));
    }

    // ----------------------------------------------------------------- 权益

    public Result<List<CloudEntitlement>> listEntitlements(LocalWorkspace workspace) {
        Result<CloudWorkspace> resolved = requireResolvedWorkspace(workspace);
        if (resolved.isFailure()) {
            return Result.failure(resolved.code(), resolved.message());
        }
        Result<Void> registered = ensureLocalDeviceRegistered(workspace, resolved.value().id());
        if (registered.isFailure()) {
            return Result.failure(registered.code(), registered.message());
        }
        return callWorkspaceApi(workspace,
                client -> client.listEntitlements(resolved.value().id()));
    }

    // ------------------------------------------------------------- 账号资料

    public Result<CloudAccount> account() {
        String invalid = validateCloudOperation(null, false);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        return callApi(CloudApiClient::account);
    }

    /** 更新云端显示名（服务端白名单字段，1..200 字符）。 */
    public Result<CloudAccount> updateDisplayName(String displayName) {
        String invalid = validateCloudOperation(null, false);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        String value = displayName == null ? "" : displayName.trim();
        if (value.isEmpty() || value.length() > 200) {
            return Result.failure(CODE_INVALID_ARGUMENT, messageForCode(CODE_INVALID_ARGUMENT));
        }
        return callApi(client -> client.updateDisplayName(value));
    }

    /** 关闭后台恢复线程；应用退出时调用（不关闭 CloudSessionManager）。 */
    public void close() {
        restoreExecutor.shutdownNow();
    }

    // ---------------------------------------------------------------- 内部

    private CloudSessionSnapshot sessionSnapshot() {
        if (session == null) {
            return new CloudSessionSnapshot(CloudSessionState.LOCAL, null, null, null, null,
                    null, 0L, false, null);
        }
        return session.snapshot();
    }

    /**
     * 前置校验：配置、工作区、会话状态。返回 null 表示可以继续；否则返回稳定错误码。
     * 只检查本地状态，不访问网络。
     */
    private String validateCloudOperation(LocalWorkspace workspace, boolean requireWorkspace) {
        if (!isConfigured()) {
            return CODE_CLOUD_NOT_CONFIGURED;
        }
        if (requireWorkspace) {
            if (workspace == null) {
                return CODE_WORKSPACE_REQUIRED;
            }
            if (!workspace.verified()) {
                return CODE_WORKSPACE_NOT_VERIFIED;
            }
        }
        CloudSessionState state = sessionSnapshot().state();
        if (state == CloudSessionState.LOCAL) {
            return CODE_NOT_AUTHENTICATED;
        }
        if (state == CloudSessionState.EXPIRED) {
            return CODE_SESSION_EXPIRED;
        }
        return null;
    }

    private Result<CloudWorkspace> requireResolvedWorkspace(LocalWorkspace workspace) {
        String invalid = validateCloudOperation(workspace, true);
        if (invalid != null) {
            return Result.failure(invalid, messageForCode(invalid));
        }
        return resolveServerWorkspace(workspace, true);
    }

    private Result<CloudWorkspace> resolveServerWorkspace(LocalWorkspace workspace, boolean allowCache) {
        if (allowCache) {
            synchronized (stateLock) {
                CloudWorkspace cached = workspaceBindings.get(workspace.id());
                if (cached != null) {
                    return Result.success(cached);
                }
            }
        }
        Result<List<CloudWorkspace>> listed = callApi(CloudApiClient::listWorkspaces);
        if (listed.isFailure()) {
            recordWorkspaceBindingError(workspace.id(), listed.code());
            return Result.failure(listed.code(), listed.message());
        }
        CloudWorkspace match = findWorkspace(listed.value(), workspace.id());
        if (match == null) {
            synchronized (stateLock) {
                workspaceBindings.remove(workspace.id());
            }
            recordWorkspaceBindingError(workspace.id(), CODE_CLOUD_WORKSPACE_NOT_BOUND);
            return Result.failure(CODE_CLOUD_WORKSPACE_NOT_BOUND,
                    messageForCode(CODE_CLOUD_WORKSPACE_NOT_BOUND));
        }
        synchronized (stateLock) {
            workspaceBindings.put(workspace.id(), match);
            workspaceBindingErrors.remove(workspace.id());
        }
        return Result.success(match);
    }

    /**
     * 调用 Cloud API 并统一映射失败：401/403/409/5xx/网络错误都返回 Result，
     * 不向本地业务抛异常。CloudApiClient 会把 5xx/网络状态同步给 CloudSessionManager。
     */
    private <T> Result<T> callApi(Function<CloudApiClient, CloudApiResult<T>> call) {
        return callApiWith(cachedApiClient(), call);
    }

    /** 工作区级调用：自动注入稳定 X-Device-Key；设备登记端点本身也带该键。 */
    private <T> Result<T> callWorkspaceApi(LocalWorkspace workspace,
                                           Function<CloudApiClient, CloudApiResult<T>> call) {
        return callApiWith(cachedApiClient().withDeviceKey(deviceKeyFor(workspace)), call);
    }

    private CloudApiClient cachedApiClient() {
        CloudApiClient client = cachedApiClient;
        if (client == null) {
            client = session.cloudApiClient();
            cachedApiClient = client;
        }
        return client;
    }

    private <T> Result<T> callApiWith(CloudApiClient client,
                                      Function<CloudApiClient, CloudApiResult<T>> call) {
        try {
            CloudApiResult<T> result = call.apply(client);
            if (result == null) {
                return Result.failure("INVALID_RESPONSE", "云服务响应无法解析");
            }
            if (result.isFailure()) {
                CloudApiError error = result.error();
                return Result.failure(error.code().name(), safeApiMessage(error));
            }
            return Result.success(result.value());
        } catch (RuntimeException failure) {
            return Result.failure(CODE_CLOUD_ERROR, "云操作失败");
        }
    }

    private static String safeApiMessage(CloudApiError error) {
        return "云服务返回错误：" + (error == null ? "UNKNOWN" : error.code().name());
    }

    private List<AccountIdentity> cloudAccountsFor(LocalWorkspace workspace) {
        if (workspace == null) {
            return List.of();
        }
        List<AccountIdentity> accounts = new ArrayList<>();
        for (AccountIdentity account : registry.listAccountsForWorkspace(workspace.id())) {
            if (account.cloud()) {
                accounts.add(account);
            }
        }
        return accounts;
    }

    private AccountIdentity resolveCurrentAccount(CloudSessionSnapshot sessionSnapshot,
                                                  List<AccountIdentity> boundAccounts) {
        if (sessionSnapshot != null && sessionSnapshot.issuer() != null
                && sessionSnapshot.subject() != null) {
            try {
                for (AccountIdentity account : registry.listAccounts()) {
                    if (account.cloud()
                            && equalsTrim(account.issuer(), sessionSnapshot.issuer())
                            && equalsTrim(account.externalSubject(), sessionSnapshot.subject())) {
                        return account;
                    }
                }
            } catch (RuntimeException ignored) {
                // 身份库读取失败时退回绑定/内存指针，不阻塞 UI。
            }
        }
        if (boundAccounts != null && boundAccounts.size() == 1) {
            return boundAccounts.get(0);
        }
        String id = currentAccountId();
        if (id != null) {
            try {
                return registry.findAccount(id).orElse(null);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private AccountIdentity findOrCreateCloudAccount(String issuer, String subject,
                                                     String email, String displayName) {
        AccountIdentity existing = findCloudAccount(issuer, subject);
        if (existing != null) {
            return existing;
        }
        try {
            return registry.createAccount(AccountIdentity.KIND_CLOUD, displayName, email, subject, issuer);
        } catch (RuntimeException failure) {
            AccountIdentity raced = findCloudAccount(issuer, subject);
            if (raced != null) {
                return raced;
            }
            throw failure;
        }
    }

    private AccountIdentity findCloudAccount(String issuer, String subject) {
        for (AccountIdentity account : registry.listAccounts()) {
            if (account.cloud()
                    && equalsTrim(account.issuer(), issuer)
                    && equalsTrim(account.externalSubject(), subject)) {
                return account;
            }
        }
        return null;
    }

    private static CloudWorkspace findWorkspace(List<CloudWorkspace> workspaces, String clientWorkspaceId) {
        if (workspaces == null || clientWorkspaceId == null) {
            return null;
        }
        for (CloudWorkspace workspace : workspaces) {
            if (clientWorkspaceId.equals(workspace.clientWorkspaceId())) {
                return workspace;
            }
        }
        return null;
    }

    private void recordWorkspaceBindingError(String workspaceId, String code) {
        if (workspaceId == null) {
            return;
        }
        synchronized (stateLock) {
            if (code == null) {
                workspaceBindingErrors.remove(workspaceId);
            } else {
                workspaceBindingErrors.put(workspaceId, code);
            }
        }
    }

    private void clearWorkspaceBinding(String workspaceId) {
        if (workspaceId == null) {
            return;
        }
        synchronized (stateLock) {
            workspaceBindings.remove(workspaceId);
            workspaceBindingErrors.remove(workspaceId);
        }
    }

    private String currentAccountId() {
        synchronized (stateLock) {
            return currentAccountId;
        }
    }

    private static boolean equalsTrim(String first, String second) {
        return first != null && second != null && first.trim().equals(second.trim());
    }

    private static String messageForCode(String code) {
        if (code == null) {
            return "";
        }
        return switch (code) {
            case CODE_CLOUD_NOT_CONFIGURED -> "本地模式，云服务未连接";
            case CODE_WORKSPACE_REQUIRED -> "请先选择工作区";
            case CODE_WORKSPACE_NOT_VERIFIED -> "工作区尚未通过校验";
            case CODE_NOT_AUTHENTICATED -> "尚未登录云账号";
            case CODE_SESSION_EXPIRED -> "云会话已过期，请重新登录";
            case CODE_NOT_BOUND -> "当前工作区尚未绑定云账号";
            case CODE_AMBIGUOUS_CLOUD_ACCOUNT -> "当前工作区绑定了多个云账号，无法自动处理";
            case CODE_WORKSPACE_BOUND_TO_OTHER ->
                    "工作区已绑定其他云账号，需要用户显式转移归属（不会自动解绑）";
            case CODE_CONFIRMATION_REQUIRED -> "此操作需要用户显式确认";
            case CODE_WORKSPACE_NOT_FOUND -> "工作区不存在";
            case CODE_ACCOUNT_NOT_FOUND -> "云账号不存在";
            case CODE_ACCOUNT_NOT_CLOUD -> "只有云账号可以绑定工作区";
            case CODE_CONCURRENT_BINDING_CONFLICT -> "归属状态已被其他操作改变，请刷新后重试";
            case CODE_ACCOUNT_KEY_UNAVAILABLE -> "云账号键无法派生";
            case CODE_CLOUD_WORKSPACE_NOT_BOUND -> "当前工作区尚未绑定云工作区";
            case CODE_IDENTITY_ERROR -> "本地身份库操作失败";
            case CODE_INVALID_ARGUMENT -> "参数无效";
            case CODE_TOKENS_MISSING -> "本机没有可用的云会话令牌";
            default -> "云操作失败";
        };
    }

    /**
     * 供云备份模块使用的本工作区 API 客户端（自动注入稳定 X-Device-Key）。
     *
     * <p>返回对象不暴露令牌；调用仍走 {@link CloudApiClient} 的 401 刷新/错误映射。
     * 未配置/未登录时调用会得到明确的失败结果，不会把异常抛到本地业务。</p>
     */
    public CloudApiClient apiClientForWorkspace(LocalWorkspace workspace) {
        return cachedApiClient().withDeviceKey(deviceKeyFor(workspace));
    }

    /**
     * 确保当前本地工作区已有云端绑定；优先使用内存缓存，未命中时按 clientWorkspaceId 查询。
     * 不改变归属（只读解析），供云备份在启用/查询前确认有远端 workspace id。
     */
    public Result<CloudWorkspaceBinding> ensureWorkspaceBinding(LocalWorkspace workspace) {
        if (workspace == null) {
            return Result.failure(CODE_WORKSPACE_REQUIRED, messageForCode(CODE_WORKSPACE_REQUIRED));
        }
        Optional<CloudWorkspaceBinding> cached = cachedWorkspaceBinding(workspace);
        if (cached.isPresent()) {
            return Result.success(cached.get());
        }
        Result<CloudWorkspace> resolved = refreshWorkspaceBinding(workspace);
        if (resolved.isFailure()) {
            return Result.failure(resolved.code(), resolved.message());
        }
        if (resolved.value() == null) {
            return Result.failure("INVALID_RESPONSE", "云服务响应无法解析");
        }
        return Result.success(CloudWorkspaceBinding.from(resolved.value()));
    }

    /** 当前快照对应的云端工作区（只读缓存，不访问网络）。 */
    public Optional<CloudWorkspaceBinding> cachedWorkspaceBinding(LocalWorkspace workspace) {
        if (workspace == null) {
            return Optional.empty();
        }
        synchronized (stateLock) {
            CloudWorkspace cached = workspaceBindings.get(workspace.id());
            return cached == null ? Optional.empty() : Optional.of(CloudWorkspaceBinding.from(cached));
        }
    }
}

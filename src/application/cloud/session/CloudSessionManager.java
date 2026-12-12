package application.cloud.session;

import application.cloud.CloudTokenStore;
import application.cloud.CloudTokens;
import application.cloud.api.CloudApiClient;
import application.cloud.oidc.AccountKeys;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;
import application.cloud.oidc.DesktopBrowserLauncher;
import application.cloud.oidc.JwtVerifier;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcConfigurationException;
import application.cloud.oidc.OidcDiscoveryException;
import application.cloud.oidc.OidcNetworkException;
import application.cloud.oidc.OidcSettings;
import application.cloud.oidc.OidcTokenException;
import application.cloud.api.CloudApiErrorCode;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.Objects;

/**
 * 云会话生命周期：
 * 登录（外部浏览器 + PKCE）、restore、刷新轮换、登出（revocation + end_session + 删除令牌）、
 * 状态机与不含令牌的快照。
 *
 * <p>令牌只经由 {@link CloudTokenStore} 保存/读取/删除；本类不写 identity.db、配置或日志。
 * 所有失败都不会删除本地业务数据，也不会把异常抛到本地业务主流程（API 客户端会把错误映射为结果）。</p>
 */
public final class CloudSessionManager implements CloudApiClient.AccessTokenSource {

    /** access token 提前刷新的安全窗口。 */
    private static final long REFRESH_SKEW_SECONDS = 60L;

    private final OidcSettings settings;
    private final OidcClient oidcClient;
    private final CloudTokenStore tokenStore;
    private final Clock clock;
    private final Object lock = new Object();

    private CloudSessionState state = CloudSessionState.LOCAL;
    private CloudTokens tokens;
    private String accountKey;
    private String subject;
    private String email;
    private String displayName;
    private String lastErrorCode;

    /** 纯本地模式：没有任何 OIDC 配置，永远 LOCAL（仍可调用 snapshot）。 */
    public static CloudSessionManager localOnly(CloudTokenStore tokenStore) {
        return new CloudSessionManager(null, null, tokenStore, Clock.systemUTC());
    }

    /** 生产构造：使用配置创建独立 OidcClient。 */
    public static CloudSessionManager configured(OidcSettings settings, CloudTokenStore tokenStore) {
        return new CloudSessionManager(settings, new OidcClient(settings), tokenStore, Clock.systemUTC());
    }

    /** 从系统属性/环境变量（FA_OIDC_* / FA_CLOUD_*）创建会话管理器。 */
    public static CloudSessionManager fromEnvironment(CloudTokenStore tokenStore) {
        return configured(OidcSettings.fromEnvironment(), tokenStore);
    }

    public CloudSessionManager(OidcSettings settings, OidcClient oidcClient, CloudTokenStore tokenStore,
                               Clock clock) {
        if ((settings == null) != (oidcClient == null)) {
            throw new IllegalArgumentException("settings 与 oidcClient 必须同时为 null 或同时提供");
        }
        this.settings = settings;
        this.oidcClient = oidcClient;
        this.tokenStore = Objects.requireNonNull(tokenStore, "tokenStore");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public boolean isConfigured() {
        return settings != null && oidcClient != null;
    }

    public CloudSessionState state() {
        synchronized (lock) {
            return state;
        }
    }

    /** 不含令牌明文的快照。 */
    public CloudSessionSnapshot snapshot() {
        synchronized (lock) {
            long expiresAt = tokens == null ? 0L : tokens.expiresAtEpochSeconds();
            boolean hasRefresh = tokens != null && tokens.refreshToken() != null
                    && !tokens.refreshToken().isBlank();
            return new CloudSessionSnapshot(state, settings == null ? null : settings.issuer().toString(),
                    subject, email, displayName, accountKey, expiresAt, hasRefresh, lastErrorCode);
        }
    }

    /**
     * 交互式登录：系统浏览器 + 授权码 + PKCE。成功后把令牌保存到 CloudTokenStore。
     *
     * @throws CloudAuthException 配置/取消/超时/校验失败；本地功能不受影响
     */
    public AuthorizationResult signIn() {
        return signIn(new DesktopBrowserLauncher());
    }

    /** 注入浏览器实现的登录入口（测试脚本/e2e 使用）。 */
    public AuthorizationResult signIn(application.cloud.oidc.BrowserLauncher browserLauncher) {
        requireConfigured();
        if (!tokenStore.available()) {
            synchronized (lock) {
                state = CloudSessionState.SERVICE_UNAVAILABLE;
                lastErrorCode = CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name();
            }
            throw new CloudAuthException(CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE,
                    "安全凭据存储不可用，无法保存云令牌");
        }
        AuthorizationResult result;
        try {
            result = oidcClient.authorize(browserLauncher);
        } catch (CloudAuthException e) {
            synchronized (lock) {
                lastErrorCode = e.code().name();
                if (e.code() == CloudAuthErrorCode.NETWORK
                        || e.code() == CloudAuthErrorCode.SERVICE_UNAVAILABLE
                        || e.code() == CloudAuthErrorCode.TIMEOUT) {
                    state = CloudSessionState.SERVICE_UNAVAILABLE;
                } else {
                    // 没有建立云端会话：保持 LOCAL，但记录失败原因供 UI 解释。
                    state = CloudSessionState.LOCAL;
                }
            }
            throw e;
        }
        synchronized (lock) {
            saveTokens(result.accountKey(), result.tokens());
            accountKey = result.accountKey();
            subject = result.subject();
            email = result.email();
            displayName = result.displayName();
            tokens = result.tokens();
            state = CloudSessionState.AUTHENTICATED;
            lastErrorCode = null;
        }
        return result;
    }

    /** 取消正在进行的登录（UI 取消按钮/关闭窗口）。 */
    public void cancelSignIn() {
        if (oidcClient != null) {
            oidcClient.cancelAuthorization();
        }
    }

    /**
     * 用已知 accountKey 恢复会话。
     *
     * <p>令牌不存在 → LOCAL；令牌仍有效 → AUTHENTICATED；可刷新 → 刷新；
     * refresh_token 失效 → EXPIRED；IdP/网络不可达 → OFFLINE_SESSION（本地继续可用）。</p>
     */
    public void restore(String accountKey) {
        Objects.requireNonNull(accountKey, "accountKey");
        if (!isConfigured() || !tokenStore.available()) {
            synchronized (lock) {
                state = CloudSessionState.LOCAL;
                lastErrorCode = isConfigured() ? CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name() : null;
            }
            return;
        }
        CloudTokens loaded;
        try {
            loaded = tokenStore.load(accountKey).orElse(null);
        } catch (RuntimeException e) {
            synchronized (lock) {
                state = CloudSessionState.LOCAL;
                lastErrorCode = CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name();
            }
            return;
        }
        synchronized (lock) {
            this.accountKey = accountKey;
            if (loaded == null) {
                tokens = null;
                state = CloudSessionState.LOCAL;
                return;
            }
            this.tokens = loaded;
        }
        long now = clock.instant().getEpochSecond();
        if (loaded.expiresAtEpochSeconds() - REFRESH_SKEW_SECONDS > now) {
            try {
                JwtVerifier.VerifiedJwt access = oidcClient.verifyAccessToken(loaded.accessToken());
                synchronized (lock) {
                    applyIdentity(access, null, accountKey);
                    state = CloudSessionState.AUTHENTICATED;
                    lastErrorCode = null;
                }
                return;
            } catch (JwtVerifier.ValidationException e) {
                if (e.failure() == JwtVerifier.Failure.TOKEN_EXPIRED) {
                    refreshAfterRestore();
                    return;
                }
                synchronized (lock) {
                    deleteTokensQuietly(accountKey);
                    tokens = null;
                    state = CloudSessionState.EXPIRED;
                    lastErrorCode = e.failure().name();
                }
                return;
            } catch (OidcNetworkException | OidcDiscoveryException e) {
                synchronized (lock) {
                    state = CloudSessionState.OFFLINE_SESSION;
                    lastErrorCode = e.code().name();
                }
                return;
            }
        }
        refreshAfterRestore();
    }

    private void refreshAfterRestore() {
        synchronized (lock) {
            try {
                refreshLocked(true);
            } catch (CloudAuthException e) {
                // refreshLocked 已设置状态（EXPIRED / OFFLINE_SESSION / SERVICE_UNAVAILABLE）。
            }
        }
    }

    /**
     * 主动刷新一次；成功返回新快照，失败按类型设置状态并抛出异常。
     */
    public CloudSessionSnapshot refreshNow() {
        requireConfigured();
        synchronized (lock) {
            refreshLocked(false);
            return snapshot();
        }
    }

    /**
     * Cloud API 客户端使用的 access token 获取入口：必要时自动刷新。
     *
     * @param forceRefresh true 表示收到 401 后强制刷新一次
     * @throws CloudAuthException 未登录/刷新失败（调用方映射为 API 结果）
     */
    @Override
    public CloudApiClient.Lease acquire(boolean forceRefresh) {
        requireConfigured();
        synchronized (lock) {
            if (tokens == null) {
                state = CloudSessionState.LOCAL;
                throw new CloudSessionException(CloudAuthErrorCode.NOT_AUTHENTICATED, "尚未登录云账号");
            }
            long now = clock.instant().getEpochSecond();
            boolean expiring = tokens.expiresAtEpochSeconds() - REFRESH_SKEW_SECONDS <= now;
            if (!forceRefresh && !expiring) {
                return lease(accountKey, tokens);
            }
            refreshLocked(false);
            return lease(accountKey, tokens);
        }
    }

    /** 默认登出（不自动打开 IdP 登出页），等价于 {@code signOut(false)}。 */
    public SignOutResult signOut() {
        return signOut(false);
    }

    /** 主动刷新并返回新快照，等价于 {@code refreshNow()}。 */
    public CloudSessionSnapshot refresh() {
        return refreshNow();
    }

    /**
     * 登出：尽力撤销 refresh_token、可选打开 end_session，然后删除本地令牌并回到 LOCAL。
     * 即使 IdP 不可达也删除本地令牌，本地功能不受影响。
     */
    public SignOutResult signOut(boolean openEndSessionInBrowser) {
        CloudTokens current;
        String currentKey;
        synchronized (lock) {
            current = tokens;
            currentKey = accountKey;
        }
        boolean revoked = false;
        boolean endSessionOpened = false;
        String errorCode = null;
        if (isConfigured() && current != null) {
              // Server commits a sid tombstone even if its IdP revocation needs a retry.
              try { cloudApiClient().logoutCurrentSession(); } catch (RuntimeException ignored) { }
            if (current.refreshToken() != null && !current.refreshToken().isBlank()) {
                try {
                    revoked = oidcClient.revoke(current.refreshToken());
                } catch (CloudAuthException e) {
                    errorCode = e.code().name();
                }
            }
            if (openEndSessionInBrowser) {
                try {
                    URI endSession = oidcClient.endSessionUri(current.idToken());
                    if (endSession != null) {
                        new DesktopBrowserLauncher().open(endSession);
                        endSessionOpened = true;
                    }
                } catch (CloudAuthException e) {
                    if (errorCode == null) {
                        errorCode = e.code().name();
                    }
                }
            }
        }
        boolean deleted;
        String finalErrorCode;
        synchronized (lock) {
            deleted = deleteTokensQuietly(currentKey);
            tokens = null;
            accountKey = null;
            subject = null;
            email = null;
            displayName = null;
            state = CloudSessionState.LOCAL;
            finalErrorCode = errorCode != null ? errorCode
                    : (deleted ? null : CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name());
            lastErrorCode = finalErrorCode;
        }
        return new SignOutResult(deleted, revoked, endSessionOpened, finalErrorCode);
    }

    /**
     * 面向 UI/e2e 的默认 Cloud API 客户端：自动带 Bearer、401 刷新重试，
     * 并把网络/服务端不可用映射回会话状态（本地功能不受影响）。
     */
    public CloudApiClient cloudApiClient() {
        requireConfigured();
        return new CloudApiClient(settings.cloudApiRoot(), this,
                HttpClient.newBuilder()
                        .connectTimeout(settings.httpTimeout())
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                settings.httpTimeout(), CloudApiClient.CLIENT_VERSION, this::onCloudUnavailable);
    }

    /** Cloud API 状态监听入口（见 {@link #cloudApiClient()}）。 */
    public void onCloudUnavailable(CloudApiErrorCode code) {
        if (code == null) {
            return;
        }
        switch (code) {
            case NETWORK_ERROR -> markNetworkUnavailable(code.name());
            case SERVICE_UNAVAILABLE, SERVER_ERROR -> markServiceUnavailable(code.name());
            default -> {
                // 其它错误由具体 API 结果承载，不改变会话状态。
            }
        }
    }

    /** 记录 Cloud API 返回 5xx/不可用时的状态（不删除令牌）。 */
    public void markServiceUnavailable(String errorCode) {
        synchronized (lock) {
            if (tokens != null) {
                state = CloudSessionState.SERVICE_UNAVAILABLE;
                lastErrorCode = errorCode;
            }
        }
    }

    /** 记录网络错误时的状态（不删除令牌，本地继续可用）。 */
    public void markNetworkUnavailable(String errorCode) {
        synchronized (lock) {
            if (tokens != null) {
                state = CloudSessionState.OFFLINE_SESSION;
                lastErrorCode = errorCode;
            }
        }
    }

    private void refreshLocked(boolean restoring) {
        if (tokens == null) {
            this.state = CloudSessionState.LOCAL;
            throw new CloudSessionException(CloudAuthErrorCode.NOT_AUTHENTICATED, "尚未登录云账号");
        }
        String refreshToken = tokens.refreshToken();
        if (refreshToken == null || refreshToken.isBlank()) {
            deleteTokensQuietly(accountKey);
            this.state = CloudSessionState.EXPIRED;
            this.lastErrorCode = CloudAuthErrorCode.INVALID_GRANT.name();
            throw new CloudSessionException(CloudAuthErrorCode.TOKEN_EXPIRED,
                    "没有可用的 refresh_token，请重新登录");
        }
        try {
            OidcClient.RefreshResult refreshed = oidcClient.refresh(refreshToken, tokens.idToken());
            saveTokens(accountKey, refreshed.tokens());
            this.tokens = refreshed.tokens();
            applyIdentity(refreshed.accessToken(), refreshed.idToken(), accountKey);
            this.state = CloudSessionState.AUTHENTICATED;
            this.lastErrorCode = null;
        } catch (OidcTokenException e) {
            if (e.reason() == OidcTokenException.Reason.INVALID_GRANT) {
                deleteTokensQuietly(accountKey);
                this.tokens = null;
                this.state = CloudSessionState.EXPIRED;
                this.lastErrorCode = CloudAuthErrorCode.INVALID_GRANT.name();
            } else {
                this.state = CloudSessionState.SERVICE_UNAVAILABLE;
                this.lastErrorCode = e.code().name();
            }
            throw e;
        } catch (OidcNetworkException e) {
            this.state = restoring ? CloudSessionState.OFFLINE_SESSION : CloudSessionState.SERVICE_UNAVAILABLE;
            this.lastErrorCode = e.code().name();
            throw e;
        } catch (OidcDiscoveryException e) {
            this.state = restoring ? CloudSessionState.OFFLINE_SESSION : CloudSessionState.SERVICE_UNAVAILABLE;
            this.lastErrorCode = e.code().name();
            throw e;
        } catch (JwtVerifier.ValidationException e) {
            deleteTokensQuietly(accountKey);
            this.tokens = null;
            this.state = CloudSessionState.EXPIRED;
            this.lastErrorCode = e.failure().name();
            throw e;
        }
    }

    private void applyIdentity(JwtVerifier.VerifiedJwt accessToken, JwtVerifier.VerifiedJwt idToken,
                               String accountKey) {
        this.accountKey = accountKey;
        this.subject = accessToken.subject();
        JwtVerifier.VerifiedJwt identity = idToken == null ? accessToken : idToken;
        String claimEmail = AuthorizationResult.claim(identity.claims(), "email");
        if (claimEmail != null) {
            this.email = claimEmail;
        }
        String claimName = AuthorizationResult.claim(identity.claims(), "name");
        if (claimName == null) {
            claimName = AuthorizationResult.claim(identity.claims(), "preferred_username");
        }
        if (claimName != null) {
            this.displayName = claimName;
        }
    }

    private CloudApiClient.Lease lease(String accountKey, CloudTokens tokens) {
        return new CloudApiClient.Lease(accountKey, tokens.accessToken(), tokens.expiresAtEpochSeconds());
    }

    private void saveTokens(String accountKey, CloudTokens tokens) {
        try {
            tokenStore.save(accountKey, tokens);
        } catch (RuntimeException e) {
            this.state = CloudSessionState.SERVICE_UNAVAILABLE;
            this.lastErrorCode = CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name();
            throw new CloudAuthException(CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE,
                    "保存云令牌失败", e);
        }
    }

    private boolean deleteTokensQuietly(String accountKey) {
        if (accountKey == null) {
            return true;
        }
        try {
            tokenStore.delete(accountKey);
            return true;
        } catch (RuntimeException e) {
            this.lastErrorCode = CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name();
            return false;
        }
    }

    private void requireConfigured() {
        if (!isConfigured()) {
            throw new OidcConfigurationException("未配置 OIDC，云账号功能不可用");
        }
    }
}

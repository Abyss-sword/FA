package application.cloud.oidc;

import application.cloud.CloudTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 桌面端 OIDC 客户端门面：discovery 缓存、JWKS 缓存、授权码 + PKCE 流程、刷新、撤销与登出 URL。
 *
 * <p>进程内单实例即可；所有令牌都返回给调用方，由 {@code CloudTokenStore} 保存，本类不落盘、不写日志。
 * 授权流程使用系统外部浏览器 + 127.0.0.1 loopback，不使用 WebView。</p>
 */
public final class OidcClient {

    private static final Duration METADATA_TTL = Duration.ofMinutes(5);

    private final OidcSettings settings;
    private final OidcDiscoveryClient discoveryClient;
    private final OidcTokenClient tokenClient;
    private final JwksClient jwksClient;
    private final Clock clock;

    private final Object metadataLock = new Object();
    private volatile OidcProviderMetadata cachedMetadata;
    private volatile Instant metadataFetchedAt = Instant.EPOCH;
    private volatile JwksClient.CachingProvider jwksProvider;
    private volatile OidcAuthorization activeAuthorization;

    public OidcClient(OidcSettings settings) {
        this(settings, HttpClient.newBuilder()
                .connectTimeout(settings.httpTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), Clock.systemUTC());
    }

    public OidcClient(OidcSettings settings, HttpClient httpClient, Clock clock) {
        this.settings = Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(httpClient, "httpClient");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.discoveryClient = new OidcDiscoveryClient(httpClient, settings.httpTimeout(),
                settings.discoveryMaxAttempts());
        this.tokenClient = new OidcTokenClient(settings, httpClient, clock);
        this.jwksClient = new JwksClient(httpClient, settings.httpTimeout(), settings.discoveryMaxAttempts());
    }

    public OidcSettings settings() {
        return settings;
    }

    /** 获取 discovery 元数据（默认缓存 5 分钟）。 */
    public OidcProviderMetadata metadata() {
        OidcProviderMetadata current = cachedMetadata;
        if (current != null && metadataFetchedAt.plus(METADATA_TTL).isAfter(clock.instant())) {
            return current;
        }
        synchronized (metadataLock) {
            current = cachedMetadata;
            if (current != null && metadataFetchedAt.plus(METADATA_TTL).isAfter(clock.instant())) {
                return current;
            }
            OidcProviderMetadata discovered = discoveryClient.discover(settings);
            cachedMetadata = discovered;
            metadataFetchedAt = clock.instant();
            jwksProvider = new JwksClient.CachingProvider(jwksClient, discovered.jwksUri(),
                    settings.jwksCacheTtl(), clock);
            return discovered;
        }
    }

    /** 启动一次授权流程（先绑定 loopback，再交给调用方打开浏览器）。 */
    public OidcAuthorization startAuthorization() {
        OidcProviderMetadata metadata = metadata();
        String verifier = Pkce.generateVerifier();
        String challenge = Pkce.challengeS256(verifier);
        String state = Pkce.generateRandomToken();
        String nonce = Pkce.generateRandomToken();
        LoopbackCallbackServer loopback = new LoopbackCallbackServer(settings.redirectUri().getPort(), state);
        URI authorizationUri;
        try {
            authorizationUri = OidcAuthorization.buildAuthorizationUri(settings, metadata, state, nonce, challenge);
        } catch (RuntimeException e) {
            loopback.close();
            throw e;
        }
        JwtVerifier idVerifier = new JwtVerifier(jwksResolver(), clock, Duration.ofSeconds(60));
        JwtVerifier accessVerifier = new JwtVerifier(jwksResolver(), clock, Duration.ofSeconds(60));
        OidcAuthorization authorization = new OidcAuthorization(settings, metadata, tokenClient, idVerifier,
                accessVerifier, loopback, state, nonce, verifier, authorizationUri,
                () -> clearActive(authorizationUri));
        activeAuthorization = authorization;
        return authorization;
    }

    /** 便捷方法：系统浏览器 + 等待结果。 */
    public AuthorizationResult authorize() {
        return authorize(new DesktopBrowserLauncher());
    }

    /** 使用指定浏览器实现（测试脚本/自定义 UI）完成一次授权。 */
    public AuthorizationResult authorize(BrowserLauncher browserLauncher) {
        try (OidcAuthorization authorization = startAuthorization()) {
            authorization.openInBrowser(browserLauncher);
            return authorization.awaitResult();
        }
    }

    /** 取消当前授权流程（例如 UI 上的“取消”按钮）。 */
    public void cancelAuthorization() {
        OidcAuthorization current = activeAuthorization;
        if (current != null) {
            current.cancel();
        }
    }

    /** 刷新令牌并校验新的 access/id token；返回值交给 CloudTokenStore 覆盖保存。 */
    public RefreshResult refresh(String refreshToken, String previousIdToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new CloudAuthException(CloudAuthErrorCode.INVALID_GRANT, "没有可用的 refresh_token");
        }
        OidcProviderMetadata metadata = metadata();
        OidcTokenClient.TokenResponse response = tokenClient.refresh(metadata, refreshToken);
        JwtVerifier.VerifiedJwt accessToken = accessVerifier().verify(response.accessToken(),
                JwtVerifier.Expectations.accessToken(settings.issuer().toString(),
                        settings.cloudApiAudience(), settings.clientId()));
        JwtVerifier.VerifiedJwt idToken = null;
        String effectiveIdToken = previousIdToken;
        if (response.idToken() != null && !response.idToken().isBlank()) {
            idToken = idVerifier().verify(response.idToken(), new JwtVerifier.Expectations(
                    settings.issuer().toString(), settings.clientId(), settings.clientId(), null, false));
            if (!idToken.subject().equals(accessToken.subject())) {
                throw new JwtVerifier.ValidationException(JwtVerifier.Failure.SUBJECT_MISMATCH,
                        "刷新后的 ID Token 与 access token 的 sub 不一致");
            }
            effectiveIdToken = response.idToken();
        }
        String effectiveRefresh = response.refreshToken() == null || response.refreshToken().isBlank()
                ? refreshToken : response.refreshToken();
        String scope = response.scope() == null || response.scope().isBlank()
                ? settings.scopeString() : response.scope();
        CloudTokens tokens = new CloudTokens(response.accessToken(), effectiveRefresh, effectiveIdToken,
                "Bearer", accessToken.expiresAt().getEpochSecond(), scope);
        return new RefreshResult(tokens, accessToken, idToken);
    }

    /** 用 JWKS 校验任意 access token（iss/aud/exp/签名）。 */
    public JwtVerifier.VerifiedJwt verifyAccessToken(String accessToken) {
        return accessVerifier().verify(accessToken, JwtVerifier.Expectations.accessToken(
                settings.issuer().toString(), settings.cloudApiAudience(), settings.clientId()));
    }

    /** 撤销 refresh_token；IdP 未声明 revocation 端点时返回 false。 */
    public boolean revoke(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return false;
        }
        return tokenClient.revoke(metadata(), refreshToken);
    }

    /** 构造 RP-Initiated Logout URL；未声明端点时返回 null。 */
    public URI endSessionUri(String idToken) {
        return tokenClient.endSessionUri(metadata(), idToken);
    }

    /** 绑定到具体 session 的校验器（JWKS 共享缓存）。 */
    private JwtVerifier accessVerifier() {
        return new JwtVerifier(jwksResolver(), clock, Duration.ofSeconds(60));
    }

    private JwtVerifier idVerifier() {
        return new JwtVerifier(jwksResolver(), clock, Duration.ofSeconds(60));
    }

    private JwtVerifier.SigningKeyResolver jwksResolver() {
        JwksClient.CachingProvider provider = jwksProvider;
        if (provider == null) {
            metadata();
            provider = jwksProvider;
        }
        return provider;
    }

    private void clearActive(URI authorizationUri) {
        OidcAuthorization current = activeAuthorization;
        if (current != null && current.authorizationUri().equals(authorizationUri)) {
            activeAuthorization = null;
        }
    }

    /** 刷新结果；toString 不含令牌明文。 */
    public record RefreshResult(CloudTokens tokens, JwtVerifier.VerifiedJwt accessToken,
                                JwtVerifier.VerifiedJwt idToken) {

        @Override
        public String toString() {
            return "RefreshResult{tokens=***, expiresAt="
                    + (tokens == null ? 0 : tokens.expiresAtEpochSeconds()) + "}";
        }
    }
}

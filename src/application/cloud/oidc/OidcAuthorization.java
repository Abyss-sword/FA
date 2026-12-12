package application.cloud.oidc;

import application.cloud.CloudTokens;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 一次进行中的授权请求：PKCE、state、nonce、loopback 回调与 token 交换。
 *
 * <p>典型用法：</p>
 * <pre>{@code
 * try (OidcAuthorization auth = client.startAuthorization()) {
 *     auth.openInBrowser(new DesktopBrowserLauncher());
 *     AuthorizationResult result = auth.awaitResult();
 * }
 * }</pre>
 *
 * <p>测试/端到端脚本可直接读取 {@link #authorizationUri()} 驱动脚本浏览器，
 * 再调用 {@link #awaitResult()}。{@link #cancel()} 可随时取消。</p>
 */
public final class OidcAuthorization implements AutoCloseable {

    private final OidcSettings settings;
    private final OidcProviderMetadata metadata;
    private final OidcTokenClient tokenClient;
    private final JwtVerifier idTokenVerifier;
    private final JwtVerifier accessTokenVerifier;
    private final LoopbackCallbackServer loopback;
    private final String state;
    private final String nonce;
    private final String codeVerifier;
    private final URI authorizationUri;
    private final Runnable onClosed;
    private final Object closeLock = new Object();
    private boolean closed;

    OidcAuthorization(OidcSettings settings,
                      OidcProviderMetadata metadata,
                      OidcTokenClient tokenClient,
                      JwtVerifier idTokenVerifier,
                      JwtVerifier accessTokenVerifier,
                      LoopbackCallbackServer loopback,
                      String state,
                      String nonce,
                      String codeVerifier,
                      URI authorizationUri,
                      Runnable onClosed) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.tokenClient = Objects.requireNonNull(tokenClient, "tokenClient");
        this.idTokenVerifier = Objects.requireNonNull(idTokenVerifier, "idTokenVerifier");
        this.accessTokenVerifier = Objects.requireNonNull(accessTokenVerifier, "accessTokenVerifier");
        this.loopback = Objects.requireNonNull(loopback, "loopback");
        this.state = Objects.requireNonNull(state, "state");
        this.nonce = Objects.requireNonNull(nonce, "nonce");
        this.codeVerifier = Objects.requireNonNull(codeVerifier, "codeVerifier");
        this.authorizationUri = Objects.requireNonNull(authorizationUri, "authorizationUri");
        this.onClosed = onClosed == null ? () -> { } : onClosed;
    }

    /** IdP 授权 URL（包含 state/challenge；不得写入日志）。 */
    public URI authorizationUri() {
        return authorizationUri;
    }

    /** loopback 实际绑定端口（通常等于 settings.redirectUri().getPort()）。 */
    public int loopbackPort() {
        return loopback.port();
    }

    /** 用系统浏览器（或测试脚本）打开授权 URL。 */
    public void openInBrowser(BrowserLauncher launcher) {
        Objects.requireNonNull(launcher, "launcher");
        try {
            launcher.open(authorizationUri);
        } catch (CloudAuthException e) {
            close();
            throw e;
        } catch (RuntimeException e) {
            close();
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "启动浏览器失败");
        }
    }

    /** 等待回调、校验 state、兑换并校验令牌；无论成败都会关闭 loopback。 */
    public AuthorizationResult awaitResult() {
        try {
            LoopbackCallbackServer.Callback callback = loopback.await(settings.loopbackTimeout());
            if (callback.isError()) {
                throw new OidcAuthorizationException(CloudAuthErrorCode.AUTHORIZATION_DENIED,
                        "IdP 返回授权错误", callback.error());
            }
            if (!state.equals(callback.state())) {
                // LoopbackCallbackServer 会忽略 state 不匹配的回调；这里保留最后一道防线。
                throw new OidcAuthorizationException(CloudAuthErrorCode.STATE_MISMATCH,
                        "授权回调 state 不匹配");
            }
            OidcTokenClient.TokenResponse tokenResponse = tokenClient.exchangeCode(metadata,
                    callback.code(), codeVerifier);
            if (tokenResponse.idToken() == null || tokenResponse.idToken().isBlank()) {
                throw new OidcTokenException(OidcTokenException.Reason.INVALID_RESPONSE, 200,
                        "OIDC 响应缺少 id_token");
            }
            JwtVerifier.VerifiedJwt idToken = idTokenVerifier.verify(tokenResponse.idToken(),
                    JwtVerifier.Expectations.idToken(settings.issuer().toString(), settings.clientId(), nonce));
            JwtVerifier.VerifiedJwt accessToken = accessTokenVerifier.verify(tokenResponse.accessToken(),
                    JwtVerifier.Expectations.accessToken(settings.issuer().toString(),
                            settings.cloudApiAudience(), settings.clientId()));
            if (!idToken.subject().equals(accessToken.subject())) {
                throw new JwtVerifier.ValidationException(JwtVerifier.Failure.SUBJECT_MISMATCH,
                        "ID Token 与 access token 的 sub 不一致");
            }
            String scope = tokenResponse.scope() == null || tokenResponse.scope().isBlank()
                    ? settings.scopeString() : tokenResponse.scope();
            CloudTokens tokens = new CloudTokens(tokenResponse.accessToken(), tokenResponse.refreshToken(),
                    tokenResponse.idToken(), "Bearer", accessToken.expiresAt().getEpochSecond(), scope);
            String issuer = settings.issuer().toString();
            String email = AuthorizationResult.claim(idToken.claims(), "email");
            String displayName = displayName(idToken);
            return new AuthorizationResult(tokens, idToken, accessToken, issuer, idToken.subject(), email,
                    displayName, AccountKeys.derive(issuer, idToken.subject()));
        } finally {
            close();
        }
    }

    /** 取消授权等待并关闭 loopback。 */
    public void cancel() {
        loopback.cancel();
    }

    @Override
    public void close() {
        synchronized (closeLock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        loopback.close();
        onClosed.run();
    }

    private static String displayName(JwtVerifier.VerifiedJwt token) {
        String name = AuthorizationResult.claim(token.claims(), "name");
        if (name != null) {
            return name;
        }
        String preferred = AuthorizationResult.claim(token.claims(), "preferred_username");
        if (preferred != null) {
            return preferred;
        }
        return null;
    }

    static URI buildAuthorizationUri(OidcSettings settings, OidcProviderMetadata metadata,
                                     String state, String nonce, String challenge) {
        StringBuilder url = new StringBuilder(metadata.authorizationEndpoint().toString());
        char separator = metadata.authorizationEndpoint().toString().contains("?") ? '&' : '?';
        url.append(separator).append("response_type=code");
        url.append("&client_id=").append(encode(settings.clientId()));
        url.append("&redirect_uri=").append(encode(settings.redirectUri().toString()));
        url.append("&scope=").append(encode(settings.scopeString()));
        url.append("&state=").append(encode(state));
        url.append("&nonce=").append(encode(nonce));
        url.append("&code_challenge_method=S256");
        url.append("&prompt=login&max_age=0");
        url.append("&code_challenge=").append(encode(challenge));
        return URI.create(url.toString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}

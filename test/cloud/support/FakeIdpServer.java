package cloud.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import util.SimpleJson;

/**
 * 进程内假 OIDC IdP：discovery、JWKS、authorize（自动同意）、token（授权码/刷新）、revocation。
 *
 * <p>只用于单元测试；不会访问网络外部地址。每个实例使用独立 RSA 密钥与随机端口。</p>
 */
public final class FakeIdpServer implements AutoCloseable {

    private static final String REALM_PATH = "/realms/test";
    private static final String CLIENT_ID = "fitnessanalyzer-desktop";
    private static final String CLOUD_AUDIENCE = "fitnessanalyzer-cloud-api";
    private static final String SUBJECT = "user-123";

    /** authorize 请求的已解析参数。 */
    public record AuthorizeRequest(String responseType, String clientId, String redirectUri, String scope,
                                   String state, String nonce, String codeChallenge,
                                   String codeChallengeMethod) {
    }

    /** token 请求的已解析参数。 */
    public record TokenRequest(String grantType, String code, String redirectUri, String clientId,
                               String codeVerifier, String refreshToken) {
    }

    private record AuthorizationCode(String nonce, String redirectUri, String clientId,
                                     String state, String codeChallenge) {
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final TestRsaKey key;
    private final String issuer;
    private final AtomicInteger discoveryRequests = new AtomicInteger();
    private final AtomicInteger jwksRequests = new AtomicInteger();
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final AtomicInteger revocationRequests = new AtomicInteger();
    private final AtomicInteger discoveryFailuresRemaining = new AtomicInteger();
    private final AtomicInteger tokenSequence = new AtomicInteger();
    private final AtomicInteger refreshSequence = new AtomicInteger();
    private final Map<String, AuthorizationCode> codes = new ConcurrentHashMap<>();
    private final List<AuthorizeRequest> authorizeRequestList = new CopyOnWriteArrayList<>();
    private final List<TokenRequest> tokenRequestList = new CopyOnWriteArrayList<>();
    private final List<String> revokedTokens = new CopyOnWriteArrayList<>();
    private final java.util.Set<String> validRefreshTokens = ConcurrentHashMap.newKeySet();

    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile int tokenEndpointStatus;
    private volatile boolean refreshInvalidGrant;
    private volatile String idTokenNonceOverride;
    private volatile String discoveryIssuerOverride;
    private volatile List<String> accessTokenAudience = List.of(CLOUD_AUDIENCE);
    private final Map<String, Object> discoveryOverrides = new ConcurrentHashMap<>();

    private FakeIdpServer() {
        int port = FreePorts.freePort();
        this.issuer = "http://127.0.0.1:" + port + REALM_PATH;
        this.key = new TestRsaKey("test-key-1");
        try {
            this.server = HttpServer.create(new InetSocketAddress(
                    InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), 0);
        } catch (IOException e) {
            throw new IllegalStateException("无法启动假 IdP", e);
        }
        this.executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "fake-idp");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext(REALM_PATH + "/.well-known/openid-configuration", this::handleDiscovery);
        server.createContext(REALM_PATH + "/authorize", this::handleAuthorize);
        server.createContext(REALM_PATH + "/token", this::handleToken);
        server.createContext(REALM_PATH + "/jwks", this::handleJwks);
        server.createContext(REALM_PATH + "/revoke", this::handleRevoke);
        server.createContext(REALM_PATH + "/logout", exchange -> respond(exchange, 200, "{}"));
        server.start();
    }

    public static FakeIdpServer start() {
        return new FakeIdpServer();
    }

    public String issuer() {
        return issuer;
    }

    public URI issuerUri() {
        return URI.create(issuer);
    }

    public URI discoveryUri() {
        return URI.create(issuer + "/.well-known/openid-configuration");
    }

    public URI jwksUri() {
        return URI.create(issuer + "/jwks");
    }

    public TestRsaKey signingKey() {
        return key;
    }

    public void setDiscoveryFailures(int count) {
        discoveryFailuresRemaining.set(Math.max(0, count));
    }

    public void setTokenEndpointStatus(int status) {
        this.tokenEndpointStatus = status;
    }

    public void setRefreshInvalidGrant(boolean invalidGrant) {
        this.refreshInvalidGrant = invalidGrant;
    }

    /** 让 ID Token 使用指定 nonce（用于 nonce 不匹配负例）。 */
    public void setIdTokenNonceOverride(String nonce) {
        this.idTokenNonceOverride = nonce;
    }

    /** 覆盖 access token 的 aud（audience 负例）。 */
    public void setAccessTokenAudience(String... audience) {
        this.accessTokenAudience = List.of(audience);
    }

    /** 覆盖 discovery 返回的 issuer（issuer 不匹配负例）。 */
    public void setDiscoveryIssuerOverride(String issuer) {
        this.discoveryIssuerOverride = issuer;
    }

    /** 覆盖 discovery 响应中的单个字段（缺字段/错误算法等负例）。 */
    public void setDiscoveryOverride(String field, Object value) {
        if (value == null) {
            discoveryOverrides.remove(field);
        } else {
            discoveryOverrides.put(field, value);
        }
    }

    /** 移除 discovery 响应字段。 */
    public void removeDiscoveryField(String field) {
        discoveryOverrides.put(field, REMOVED);
    }

    private static final Object REMOVED = new Object();

    public int discoveryRequests() {
        return discoveryRequests.get();
    }

    public int jwksRequests() {
        return jwksRequests.get();
    }

    public int tokenRequests() {
        return tokenRequests.get();
    }

    public int revocationRequests() {
        return revocationRequests.get();
    }

    public List<AuthorizeRequest> authorizeRequests() {
        return List.copyOf(authorizeRequestList);
    }

    public List<TokenRequest> tokenRequestsList() {
        return List.copyOf(tokenRequestList);
    }

    public List<String> revokedTokens() {
        return List.copyOf(revokedTokens);
    }

    /** 已签发的 refresh_token（测试用）。 */
    public java.util.Set<String> validRefreshTokens() {
        return java.util.Set.copyOf(validRefreshTokens);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    private void handleDiscovery(HttpExchange exchange) throws IOException {
        discoveryRequests.incrementAndGet();
        if (discoveryFailuresRemaining.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
            respond(exchange, 500, "{\"error\":\"server_error\"}");
            return;
        }
        String base = issuer;
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("issuer", discoveryIssuerOverride == null ? issuer : discoveryIssuerOverride);
        json.put("authorization_endpoint", base + "/authorize");
        json.put("token_endpoint", base + "/token");
        json.put("jwks_uri", base + "/jwks");
        json.put("end_session_endpoint", base + "/logout");
        json.put("revocation_endpoint", base + "/revoke");
        json.put("response_types_supported", List.of("code"));
        json.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        json.put("id_token_signing_alg_values_supported", List.of("RS256"));
        json.put("code_challenge_methods_supported", List.of("S256"));
        for (Map.Entry<String, Object> override : discoveryOverrides.entrySet()) {
            if (override.getValue() == REMOVED) {
                json.remove(override.getKey());
            } else {
                json.put(override.getKey(), override.getValue());
            }
        }
        respond(exchange, 200, Json.object(json));
    }

    private void handleAuthorize(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            respond(exchange, 405, "{}");
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        AuthorizeRequest request = new AuthorizeRequest(query.get("response_type"), query.get("client_id"),
                query.get("redirect_uri"), query.get("scope"), query.get("state"), query.get("nonce"),
                query.get("code_challenge"), query.get("code_challenge_method"));
        authorizeRequestList.add(request);
        if (!"code".equals(request.responseType()) || !CLIENT_ID.equals(request.clientId())
                || request.redirectUri() == null) {
            respond(exchange, 400, "{\"error\":\"invalid_request\"}");
            return;
        }
        String code = UUID.randomUUID().toString();
        codes.put(code, new AuthorizationCode(request.nonce(), request.redirectUri(), request.clientId(),
                request.state(), request.codeChallenge()));
        String location = request.redirectUri() + "?code=" + code + "&state="
                + encode(request.state() == null ? "" : request.state());
        exchange.getResponseHeaders().set("Location", location);
        respond(exchange, 302, "");
    }

    private void handleToken(HttpExchange exchange) throws IOException {
        tokenRequests.incrementAndGet();
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            respond(exchange, 405, "{}");
            return;
        }
        Map<String, String> form = parseForm(readBody(exchange));
        TokenRequest request = new TokenRequest(form.get("grant_type"), form.get("code"),
                form.get("redirect_uri"), form.get("client_id"), form.get("code_verifier"),
                form.get("refresh_token"));
        tokenRequestList.add(request);
        int forced = tokenEndpointStatus;
        if (forced >= 300) {
            respond(exchange, forced, "{\"error\":\"server_error\"}");
            return;
        }
        if ("authorization_code".equals(request.grantType())) {
            handleAuthorizationCode(exchange, request);
            return;
        }
        if ("refresh_token".equals(request.grantType())) {
            handleRefresh(exchange, request);
            return;
        }
        respond(exchange, 400, "{\"error\":\"unsupported_grant_type\"}");
    }

    private void handleAuthorizationCode(HttpExchange exchange, TokenRequest request) throws IOException {
        AuthorizationCode stored = request.code() == null ? null : codes.remove(request.code());
        if (stored == null) {
            respond(exchange, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        if (!CLIENT_ID.equals(request.clientId()) || !stored.redirectUri().equals(request.redirectUri())) {
            respond(exchange, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        if (stored.codeChallenge() != null) {
            String expected = stored.codeChallenge();
            String actual = challenge(request.codeVerifier());
            if (!expected.equals(actual)) {
                respond(exchange, 400, "{\"error\":\"invalid_grant\"}");
                return;
            }
        }
        String accessToken = mintAccessToken();
        String idToken = mintIdToken(stored.nonce());
        String refreshToken = "rt-" + refreshSequence.incrementAndGet();
        validRefreshTokens.add(refreshToken);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("access_token", accessToken);
        json.put("refresh_token", refreshToken);
        json.put("id_token", idToken);
        json.put("token_type", "Bearer");
        json.put("expires_in", 300);
        json.put("scope", "openid profile email");
        respond(exchange, 200, Json.object(json));
    }

    private void handleRefresh(HttpExchange exchange, TokenRequest request) throws IOException {
        if (refreshInvalidGrant || request.refreshToken() == null
                || !validRefreshTokens.remove(request.refreshToken())) {
            respond(exchange, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        String accessToken = mintAccessToken();
        String idToken = mintIdToken(null);
        String refreshToken = "rt-" + refreshSequence.incrementAndGet();
        validRefreshTokens.add(refreshToken);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("access_token", accessToken);
        json.put("refresh_token", refreshToken);
        json.put("id_token", idToken);
        json.put("token_type", "Bearer");
        json.put("expires_in", 300);
        json.put("scope", "openid profile email");
        respond(exchange, 200, Json.object(json));
    }

    private String mintAccessToken() {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("sub", SUBJECT);
        claims.put("aud", accessTokenAudience);
        claims.put("azp", CLIENT_ID);
        claims.put("iat", now);
        claims.put("exp", now + 300);
        claims.put("jti", "at-" + tokenSequence.incrementAndGet());
        claims.put("scope", "openid profile email");
        return key.sign(claims);
    }

    private String mintIdToken(String nonce) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("sub", SUBJECT);
        claims.put("aud", CLIENT_ID);
        claims.put("azp", CLIENT_ID);
        claims.put("iat", now);
        claims.put("exp", now + 300);
        claims.put("email", "test@example.test");
        claims.put("name", "Test User");
        claims.put("preferred_username", "tester");
        String effectiveNonce = idTokenNonceOverride != null ? idTokenNonceOverride : nonce;
        if (effectiveNonce != null) {
            claims.put("nonce", effectiveNonce);
        }
        return key.sign(claims);
    }

    private void handleJwks(HttpExchange exchange) throws IOException {
        jwksRequests.incrementAndGet();
        respond(exchange, 200, key.jwksJson());
    }

    private void handleRevoke(HttpExchange exchange) throws IOException {
        revocationRequests.incrementAndGet();
        Map<String, String> form = parseForm(readBody(exchange));
        String token = form.get("token");
        if (token != null) {
            revokedTokens.add(token);
            validRefreshTokens.remove(token);
        }
        respond(exchange, 200, "{}");
    }

    private static String challenge(String verifier) {
        if (verifier == null) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            return "";
        }
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream input = exchange.getRequestBody()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return result;
        }
        for (String pair : rawQuery.split("&")) {
            int index = pair.indexOf('=');
            String k = index < 0 ? pair : pair.substring(0, index);
            String v = index < 0 ? "" : pair.substring(index + 1);
            result.put(URLDecoder.decode(k, StandardCharsets.UTF_8),
                    URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return result;
    }

    private static Map<String, String> parseForm(String body) {
        return parseQuery(body);
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
        exchange.close();
    }

    /** 解析 JSON 响应（测试断言用）。 */
    public static Map<String, Object> parseJsonObject(String body) {
        Object parsed = SimpleJson.parse(body);
        if (parsed instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        throw new IllegalArgumentException("not a JSON object");
    }

    /** 解析 URL 查询参数（测试断言用）。 */
    public static Map<String, String> queryOf(URI uri) {
        return parseQuery(uri.getRawQuery());
    }

    /** 测试辅助：以自动同意方式完成一次 authorize 并返回带 code/state 的回调 URI。 */
    public URI completeAuthorization(URI authorizationUri) {
        Map<String, String> query = parseQuery(authorizationUri.getRawQuery());
        String redirect = query.get("redirect_uri");
        String code = UUID.randomUUID().toString();
        codes.put(code, new AuthorizationCode(query.get("nonce"), redirect, query.get("client_id"),
                query.get("state"), query.get("code_challenge")));
        return URI.create(redirect + "?code=" + code + "&state=" + encode(query.get("state")));
    }

    /** 供测试构造一个不会被使用的空列表。 */
    public static List<String> emptyList() {
        return new ArrayList<>();
    }
}

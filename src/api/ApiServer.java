package api;

import application.JsonLite;
import application.identity.WorkspaceContext;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import util.AppLog;
import util.SimpleJson;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M5-1 本地只读 HTTPS API：默认回环、强制 TLS、一次性配对、设备令牌/撤销、IP 白名单。
 *
 * <p>模块边界：仅依赖 application/storage/model，不依赖 JavaFX/Agent/UI；后续可拆独立 Maven 模块。
 * 不提供明文 HTTP、写入、照片/凭据/密钥/备注读取。桌面端调用 {@link #pairing()} 展示配对码。</p>
 *
 * <p>3.4-A 工作区隔离：启动时把 {@link WorkspaceContext#current()} 的工作区绑定进令牌存储；
 * 设备令牌只能在其创建的工作区内使用，配对/健康响应返回 workspaceId/workspaceName。
 * 请求期若运行上下文已切到其他工作区（旧 API 未停止），直接拒绝，避免用旧工作区令牌读取新工作区数据。</p>
 */
public final class ApiServer implements AutoCloseable {

    private static final int MAX_BODY_BYTES = 8 * 1024;
    private static final int MAX_PAIR_ATTEMPTS_PER_WINDOW = 5;
    private static final Duration PAIR_WINDOW = Duration.ofMinutes(5);

    private final ApiConfig config;
    private final ApiDeviceTokenStore tokens;
    private final ApiPairingService pairing;
    private final ApiReadService reader;
    private final ApiTrainingWriteService writer = new ApiTrainingWriteService();
    private final HttpsServer server;
    private final ExecutorService executor;
    private final Map<String, AttemptCounter> pairAttempts = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicInteger requestCounter = new AtomicInteger();

    private ApiServer(ApiConfig config, HttpsServer server, ExecutorService executor) {
        this.config = config;
        this.tokens = new ApiDeviceTokenStore(PathSupport.dataDir(), config.workspaceId(),
                config.workspaceName());
        this.pairing = new ApiPairingService(tokens, config.pairingTtl(), config.maxPairAttempts(),
                config.tokenTtl());
        this.reader = new ApiReadService(config.maxHistoryDays());
        this.server = server;
        this.executor = executor;
    }

    /** 启动 HTTPS 服务；证书/端口失败时抛异常，绝不回退 HTTP。 */
    public static ApiServer start(ApiConfig config) throws IOException {
        // 启动时绑定当前工作区：显式配置优先；上下文为空（测试/headless/legacy）保持旧行为。
        ApiConfig effective = java.util.Objects.requireNonNull(config, "ApiConfig 不能为空")
                .bindCurrentWorkspace();
        HttpsServer server = HttpsServer.create(
                new InetSocketAddress(effective.bindAddress(), effective.port()), 0);
        try {
            SSLContext context = sslContext(effective);
            server.setHttpsConfigurator(new HttpsConfigurator(context));
        } catch (GeneralSecurityException | IOException failure) {
            server.stop(0);
            throw new IOException("加载 HTTPS 证书失败", failure);
        }
        ExecutorService executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "fitness-api");
            thread.setDaemon(true);
            return thread;
        });
        ApiServer api = new ApiServer(effective, server, executor);
        server.createContext("/", api::handle);
        server.setExecutor(executor);
        server.start();
        AppLog.info("本地 API 已启动：" + effective.auditSummary());
        return api;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public ApiConfig config() {
        return config;
    }

    /** 桌面端发起配对并展示配对码。 */
    public ApiPairingService pairing() {
        return pairing;
    }

    public ApiDeviceTokenStore devices() {
        return tokens;
    }

    /** 启动时绑定的工作区 id；null 表示未绑定（测试/headless/legacy 兼容）。 */
    public String workspaceId() {
        return config.workspaceId();
    }

    /** 启动时绑定的工作区名称；可为空。 */
    public String workspaceName() {
        return config.workspaceName();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String remote = exchange.getRemoteAddress() == null ? null
                    : exchange.getRemoteAddress().getAddress().getHostAddress();
            if (!config.remoteAllowed(remote)) {
                send(exchange, 403, Map.of("error", "REMOTE_ADDRESS_NOT_ALLOWED"));
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if (path.equals("/mobile") || path.startsWith("/mobile/")) {
                if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    methodNotAllowed(exchange, "GET");
                    return;
                }
                serveMobile(exchange, path);
                return;
            }
            if ("/api/v1/health".equals(path)) {
                if (!"GET".equals(method)) {
                    methodNotAllowed(exchange, "GET");
                    return;
                }
                Map<String, Object> health = new LinkedHashMap<>();
                health.put("status", "ok");
                health.put("api", "v1");
                health.put("https", true);
                // 新增字段：配对/QR 展示目标工作区；旧客户端忽略即可。
                health.put("workspaceId", config.workspaceId());
                health.put("workspaceName", config.workspaceName());
                send(exchange, 200, health);
                return;
            }
            if ("/api/v1/pair".equals(path)) {
                if (!"POST".equals(method)) {
                    methodNotAllowed(exchange, "POST");
                    return;
                }
                handlePair(exchange, remote);
                return;
            }
            Optional<ApiDevice> authenticated = authenticate(exchange);
            if (authenticated.isEmpty()) {
                return;
            }
            ApiDevice device = authenticated.get();
            if (path.startsWith("/api/v1/devices/")) {
                if (!"DELETE".equals(method)) {
                    methodNotAllowed(exchange, "DELETE");
                    return;
                }
                String id = path.substring("/api/v1/devices/".length());
                if (!device.id().equals(id)) {
                    send(exchange, 403, Map.of("error", "CAN_ONLY_REVOKE_SELF"));
                    return;
                }
                tokens.revoke(device.id());
                sendNoContent(exchange);
                return;
            }
            switch (path) {
                case "/api/v1/today" -> {
                    if (!"GET".equals(method)) { methodNotAllowed(exchange, "GET"); return; }
                    if (!device.hasScope("today")) { scopeDenied(exchange); return; }
                    LocalDate date = parseDate(query(exchange, "date"));
                    send(exchange, 200, reader.today(date, query(exchange, "plan")));
                }
                case "/api/v1/workouts" -> {
                    if (!"GET".equals(method)) { methodNotAllowed(exchange, "GET"); return; }
                    if (!device.hasScope("training")) { scopeDenied(exchange); return; }
                    LocalDate from = parseDate(query(exchange, "from"));
                    LocalDate to = parseDate(query(exchange, "to"));
                    int limit = parseLimit(query(exchange, "limit"));
                    send(exchange, 200, reader.workouts(from, to, limit, query(exchange, "plan")));
                }
                case "/api/v1/nutrition/targets" -> {
                    if (!"GET".equals(method)) { methodNotAllowed(exchange, "GET"); return; }
                    if (!device.hasScope("nutrition")) { scopeDenied(exchange); return; }
                    send(exchange, 200, reader.nutritionTargets());
                }
                case "/api/v1/training/sessions" -> {
                    if (!"POST".equals(method)) { methodNotAllowed(exchange, "POST"); return; }
                    if (!device.hasScope("training:write")) { scopeDenied(exchange); return; }
                    handleTrainingWrite(exchange);
                }
                case "/api/v1/training/prescription" -> {
                    if (!"GET".equals(method)) { methodNotAllowed(exchange, "GET"); return; }
                    if (!device.hasScope("training")) { scopeDenied(exchange); return; }
                    send(exchange, 200, reader.prescription(parseDate(query(exchange, "date")),
                            query(exchange, "workoutId"), query(exchange, "plan")));
                }
                case "/api/v1/training/plan" -> {
                    if (!"GET".equals(method)) { methodNotAllowed(exchange, "GET"); return; }
                    if (!device.hasScope("training")) { scopeDenied(exchange); return; }
                    send(exchange, 200, reader.trainingPlan(query(exchange, "plan")));
                }
                case "/api/v1/profile" -> {
                    if (!"GET".equals(method)) { methodNotAllowed(exchange, "GET"); return; }
                    if (!device.hasScope("profile")) { scopeDenied(exchange); return; }
                    send(exchange, 200, reader.profile());
                }
                default -> send(exchange, 404, Map.of("error", "NOT_FOUND"));
            }
        } catch (IllegalArgumentException badRequest) {
            send(exchange, 400, Map.of("error", "BAD_REQUEST"));
        } catch (RuntimeException failure) {
            AppLog.warn("本地 API 请求失败：" + failure.getClass().getSimpleName());
            send(exchange, 500, Map.of("error", "INTERNAL"));
        } finally {
            exchange.close();
        }
    }

    private void handleTrainingWrite(HttpExchange exchange) throws IOException {
        Map<String, Object> json;
        try {
            json = SimpleJson.asObject(SimpleJson.parse(readBody(exchange, 128 * 1024)));
        } catch (RuntimeException invalid) {
            send(exchange, 400, Map.of("error", "INVALID_JSON"));
            return;
        }
        try {
            ApiTrainingWriteService.Applied applied = writer.apply(json);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("sessionId", applied.sessionId());
            result.put("clientId", applied.clientId());
            result.put("revision", applied.revision());
            result.put("status", applied.alreadyApplied() ? "ALREADY_APPLIED" : "APPLIED");
            result.put("payloadHash", applied.payloadHash());
            result.put("serverSyncedAt", applied.serverSyncedAt());
            send(exchange, applied.alreadyApplied() ? 200 : 201, result);
        } catch (ApiTrainingWriteService.ConflictException conflict) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("error", "CONFLICT");
            result.put("code", conflict.code());
            result.put("existingRevision", conflict.existingRevision());
            send(exchange, 409, result);
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, Map.of("error", "BAD_REQUEST"));
        }
    }

    private void handlePair(HttpExchange exchange, String remote) throws IOException {
        AttemptCounter counter = pairAttempts.computeIfAbsent(remote == null ? "unknown" : remote,
                key -> new AttemptCounter());
        synchronized (counter) {
            if (counter.blockedUntil != null && Instant.now().isBefore(counter.blockedUntil)) {
                send(exchange, 429, Map.of("error", "PAIR_RATE_LIMITED"));
                return;
            }
            if (counter.windowStart == null || Instant.now().isAfter(counter.windowStart.plus(PAIR_WINDOW))) {
                counter.windowStart = Instant.now();
                counter.failures = 0;
            }
        }
        String body = readBody(exchange, MAX_BODY_BYTES);
        Map<String, Object> json;
        try {
            json = SimpleJson.asObject(SimpleJson.parse(body));
        } catch (RuntimeException invalid) {
            send(exchange, 400, Map.of("error", "INVALID_JSON"));
            return;
        }
        String code = SimpleJson.string(json, "code");
        String deviceName = SimpleJson.string(json, "deviceName");
        // QR/配对请求可选携带 workspaceId（旧客户端不传）：与当前服务绑定不一致时拒绝，
        // 防止把 A 工作区的二维码提交给 B 工作区服务后拿到可跨区使用的令牌。
        String requestedWorkspaceId = SimpleJson.string(json, "workspaceId");
        String boundWorkspaceId = config.workspaceId();
        if (requestedWorkspaceId != null && !requestedWorkspaceId.isBlank()
                && boundWorkspaceId != null && !requestedWorkspaceId.trim().equals(boundWorkspaceId)) {
            send(exchange, 403, Map.of("error", "WORKSPACE_MISMATCH"));
            return;
        }
        try {
            ApiDeviceTokenStore.IssuedToken issued = pairing.pair(code, deviceName);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("token", issued.token());
            result.put("device", deviceView(issued.device()));
            result.put("expiresAt", issued.device().expiresAt().toString());
            // 新增字段：设备最终绑定到的工作区（旧客户端忽略即可）。
            result.put("workspaceId", issued.device().workspaceId());
            result.put("workspaceName", issued.device().workspaceName());
            send(exchange, 200, result);
            synchronized (counter) {
                counter.failures = 0;
            }
        } catch (ApiPairingService.PairingException failure) {
            synchronized (counter) {
                counter.failures++;
                if (counter.failures >= MAX_PAIR_ATTEMPTS_PER_WINDOW) {
                    counter.blockedUntil = Instant.now().plus(PAIR_WINDOW);
                }
            }
            send(exchange, 401, Map.of("error", "PAIR_FAILED"));
        }
    }

    private Optional<ApiDevice> authenticate(HttpExchange exchange) throws IOException {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            Headers response = exchange.getResponseHeaders();
            response.set("WWW-Authenticate", "Bearer");
            send(exchange, 401, Map.of("error", "UNAUTHORIZED"));
            return Optional.empty();
        }
        String token = header.substring(7).trim();
        Optional<ApiDevice> device = tokens.validate(token);
        if (device.isEmpty()) {
            send(exchange, 401, Map.of("error", "UNAUTHORIZED"));
            return Optional.empty();
        }
        // 额外一道工作区校验（令牌存储已拒绝跨区绑定）：请求期上下文若已切到其他工作区，
        // 旧 API 绝不能继续用旧令牌读取新工作区的数据，直接 403。
        if (workspaceMismatch(device.get()) != null) {
            send(exchange, 403, Map.of("error", "WORKSPACE_MISMATCH"));
            return Optional.empty();
        }
        return device;
    }

    /**
     * 请求期有效工作区：优先当前 {@link WorkspaceContext}（切换后旧上下文立即失效），
     * 回退到启动时绑定值；两者都为空时返回 null，保持 3.3 旧行为（不校验）。
     */
    private String activeWorkspaceId() {
        WorkspaceContext context = WorkspaceContext.current();
        if (context != null && context.workspaceId() != null) {
            return context.workspaceId();
        }
        return config.workspaceId();
    }

    /** 设备绑定的工作区与请求期工作区不一致时返回有效工作区 id（用于日志/测试）。 */
    private String workspaceMismatch(ApiDevice device) {
        String active = activeWorkspaceId();
        if (active == null || device.workspaceId() == null) {
            return null;
        }
        return active.equals(device.workspaceId()) ? null : active;
    }

    private void send(HttpExchange exchange, int status, Object body) throws IOException {
        requestCounter.incrementAndGet();
        byte[] bytes = JsonLite.write(body).getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private void sendNoContent(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(204, -1);
    }

    private void methodNotAllowed(HttpExchange exchange, String allowed) throws IOException {
        exchange.getResponseHeaders().set("Allow", allowed);
        send(exchange, 405, Map.of("error", "METHOD_NOT_ALLOWED"));
    }

    private void scopeDenied(HttpExchange exchange) throws IOException {
        send(exchange, 403, Map.of("error", "SCOPE_DENIED"));
    }

    private void serveMobile(HttpExchange exchange, String path) throws IOException {
        String relative = path.equals("/mobile") || path.equals("/mobile/")
                ? "index.html" : path.substring("/mobile/".length());
        if (relative.isBlank() || relative.contains("..") || relative.contains("\\")
                || relative.startsWith("/")) {
            send(exchange, 404, Map.of("error", "NOT_FOUND"));
            return;
        }
        String resource = "/resources/mobile/" + relative;
        try (InputStream input = ApiServer.class.getResourceAsStream(resource)) {
            if (input == null) {
                send(exchange, 404, Map.of("error", "NOT_FOUND"));
                return;
            }
            byte[] bytes = input.readAllBytes();
            Headers headers = exchange.getResponseHeaders();
            headers.set("Content-Type", contentType(relative));
            headers.set("Cache-Control", relative.endsWith("sw.js")
                    ? "no-cache" : "public, max-age=300");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Content-Security-Policy", "default-src 'self'; script-src 'self'; "
                    + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; "
                    + "manifest-src 'self'; worker-src 'self'");
            headers.set("Service-Worker-Allowed", "/mobile/");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }

    private static String contentType(String name) {
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (name.endsWith(".webmanifest")) return "application/manifest+json; charset=utf-8";
        if (name.endsWith(".svg")) return "image/svg+xml";
        if (name.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    private static String readBody(HttpExchange exchange, int maxBytes) throws IOException {
        try (InputStream input = exchange.getRequestBody()) {
            byte[] bytes = input.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new IllegalArgumentException("请求体过大");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static String query(HttpExchange exchange, String key) {
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        for (String part : raw.split("&")) {
            int equals = part.indexOf('=');
            String name = equals < 0 ? part : part.substring(0, equals);
            if (URLDecoder.decode(name, StandardCharsets.UTF_8).equals(key)) {
                String value = equals < 0 ? "" : part.substring(equals + 1);
                return URLDecoder.decode(value, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("日期格式必须为 yyyy-MM-dd");
        }
    }

    private static int parseLimit(String value) {
        if (value == null || value.isBlank()) {
            return 50;
        }
        try {
            int limit = Integer.parseInt(value.trim());
            if (limit < 1 || limit > 200) {
                throw new IllegalArgumentException("limit 必须在 1..200");
            }
            return limit;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("limit 必须是整数");
        }
    }

    private static Map<String, Object> deviceView(ApiDevice device) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", device.id());
        view.put("name", device.name());
        view.put("scopes", new ArrayList<>(device.scopes()));
        view.put("createdAt", device.createdAt().toString());
        view.put("expiresAt", device.expiresAt().toString());
        view.put("workspaceId", device.workspaceId());
        view.put("workspaceName", device.workspaceName());
        return view;
    }

    private static SSLContext sslContext(ApiConfig config) throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(config.keyStorePath())) {
            keyStore.load(input, config.storePassword());
        }
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(keyStore, config.keyPassword());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(factory.getKeyManagers(), null, null);
        return context;
    }

    @Override
    public void close() {
        try {
            server.stop(0);
        } finally {
            executor.shutdownNow();
        }
    }

    private static final class AttemptCounter {
        private Instant windowStart;
        private int failures;
        private Instant blockedUntil;
    }

    /** 数据目录通过 StoragePaths 读取；单独包装便于 API 模块测试替换。 */
    private static final class PathSupport {
        private static java.nio.file.Path dataDir() {
            return util.StoragePaths.dataDir();
        }
    }
}

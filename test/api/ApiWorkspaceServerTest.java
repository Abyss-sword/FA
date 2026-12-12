package api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.identity.LocalWorkspace;
import application.identity.WorkspaceContext;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.SimpleJson;
import util.StoragePaths;

/**
 * 3.4-A 端到端：API 启动绑定当前工作区、配对/健康响应携带 workspaceId/workspaceName、
 * 请求期跨工作区拒绝；上下文为空时保持 3.3 旧行为。
 */
class ApiWorkspaceServerTest {

    @TempDir
    Path tempDir;

    private Path dataDir;
    private Path keyStore;
    private Path certificate;
    private ApiConfig baseConfig;
    private ApiServer server;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        keyStore = tempDir.resolve("api.p12");
        certificate = tempDir.resolve("api.cer");
        generateCertificate();
        baseConfig = new ApiConfig("127.0.0.1", 0, keyStore,
                "changeit".toCharArray(), "changeit".toCharArray(), List.of(),
                Duration.ofMinutes(5), Duration.ofHours(1), 5, 30);
        client = clientTrusting(certificate);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (server != null) server.close();
        WorkspaceContext.clearForTesting();
        Database.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Thread.sleep(150);
    }

    @Test
    @DisplayName("启动绑定工作区；配对/健康返回 workspace 字段；跨工作区令牌与请求被拒绝")
    void workspaceBindingPairingAndCrossWorkspaceRejection() throws Exception {
        WorkspaceContext.setCurrent(context("ws-a", "工作区 A"));
        server = ApiServer.start(baseConfig);
        assertEquals("ws-a", server.workspaceId(), "ApiServer 启动时必须绑定当前工作区");
        assertEquals("工作区 A", server.workspaceName());
        assertEquals("ws-a", server.devices().workspaceId(), "令牌存储必须与 API 使用同一工作区");

        HttpResponse<String> health = get("/api/v1/health", null);
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("\"workspaceId\":\"ws-a\""), health.body());
        assertTrue(health.body().contains("\"workspaceName\":\"工作区 A\""), health.body());

        ApiPairingService.PairingCode status = server.pairing().start();
        assertEquals("ws-a", status.workspaceId(), "配对状态必须携带目标工作区");
        assertEquals("工作区 A", status.workspaceName());

        // 模拟把 A 工作区的二维码提交给 B 工作区服务：配对请求携带不匹配 workspaceId 必须 403，
        // 且不消耗配对码，修正后仍可正常配对。
        HttpResponse<String> wrongWorkspace = post("/api/v1/pair",
                "{\"code\":\"" + status.code()
                        + "\",\"deviceName\":\"Pixel\",\"workspaceId\":\"ws-b\"}", null);
        assertEquals(403, wrongWorkspace.statusCode(), wrongWorkspace.body());
        assertTrue(wrongWorkspace.body().contains("WORKSPACE_MISMATCH"), wrongWorkspace.body());

        HttpResponse<String> paired = post("/api/v1/pair",
                "{\"code\":\"" + status.code() + "\",\"deviceName\":\"Pixel\"}", null);
        assertEquals(200, paired.statusCode(), paired.body());
        Map<String, Object> pair = SimpleJson.asObject(SimpleJson.parse(paired.body()));
        String token = SimpleJson.string(pair, "token");
        Map<String, Object> device = SimpleJson.asObject(pair.get("device"));
        String deviceId = SimpleJson.string(device, "id");
        assertEquals("ws-a", SimpleJson.string(pair, "workspaceId"), paired.body());
        assertEquals("工作区 A", SimpleJson.string(pair, "workspaceName"));
        assertEquals("ws-a", SimpleJson.string(device, "workspaceId"));
        assertEquals("工作区 A", SimpleJson.string(device, "workspaceName"));
        assertTrue(token != null && token.length() > 20);

        assertEquals(200, get("/api/v1/today", token).statusCode());

        // 运行上下文切到 B 工作区（等价于切换后旧 API 未停止）：旧工作区令牌必须被拒绝，
        // 不允许读取新工作区数据。
        WorkspaceContext.setCurrent(context("ws-b", "工作区 B"));
        HttpResponse<String> crossed = get("/api/v1/today", token);
        assertEquals(403, crossed.statusCode(), crossed.body());
        assertTrue(crossed.body().contains("WORKSPACE_MISMATCH"), crossed.body());

        // 切回原工作区后令牌仍有效（拒绝的是跨区访问，不是吊销设备）。
        WorkspaceContext.setCurrent(context("ws-a", "工作区 A"));
        assertEquals(200, get("/api/v1/today", token).statusCode());

        HttpResponse<String> revoked = delete("/api/v1/devices/" + deviceId, token);
        assertEquals(204, revoked.statusCode());
        assertEquals(401, get("/api/v1/today", token).statusCode(), "撤销后令牌必须失效");
    }

    @Test
    @DisplayName("上下文为空（测试/headless）时保持旧行为：不绑定工作区、配对响应字段为 null")
    void headlessWithoutContextKeepsLegacyBehavior() throws Exception {
        WorkspaceContext.clearForTesting();
        server = ApiServer.start(baseConfig);
        assertNull(server.workspaceId());
        assertNull(server.devices().workspaceId());

        HttpResponse<String> health = get("/api/v1/health", null);
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("\"workspaceId\":null"), health.body());

        ApiPairingService.PairingCode status = server.pairing().start();
        assertNull(status.workspaceId());
        HttpResponse<String> paired = post("/api/v1/pair",
                "{\"code\":\"" + status.code() + "\",\"deviceName\":\"Legacy Phone\"}", null);
        assertEquals(200, paired.statusCode(), paired.body());
        Map<String, Object> pair = SimpleJson.asObject(SimpleJson.parse(paired.body()));
        String token = SimpleJson.string(pair, "token");
        assertNull(pair.get("workspaceId"), "未绑定工作区时字段必须为 JSON null");
        assertNull(pair.get("workspaceName"));
        Map<String, Object> device = SimpleJson.asObject(pair.get("device"));
        assertNull(device.get("workspaceId"));
        assertEquals(200, get("/api/v1/today", token).statusCode());
    }

    private WorkspaceContext context(String id, String name) {
        Path root = tempDir.resolve("workspace-root");
        LocalWorkspace workspace = new LocalWorkspace(id, name, root.resolve("workspaces").resolve(id),
                LocalWorkspace.STATE_ACTIVE, Instant.now().toString(), Instant.now().toString(), 0, null);
        return new WorkspaceContext(workspace, null, root, WorkspaceContext.MODE_LOCAL);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("https://127.0.0.1:" + server.port() + path)).GET();
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("https://127.0.0.1:" + server.port() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> delete(String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(
                URI.create("https://127.0.0.1:" + server.port() + path))
                .header("Authorization", "Bearer " + token).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpClient clientTrusting(Path certificate) throws Exception {
        Path trustStore = certificate.resolveSibling("trust.p12");
        run("keytool", "-importcert", "-noprompt", "-alias", "api", "-file",
                certificate.toString(), "-keystore", trustStore.toString(), "-storetype", "PKCS12",
                "-storepass", "changeit");
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(trustStore)) {
            trust.load(input, "changeit".toCharArray());
        }
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, factory.getTrustManagers(), new java.security.SecureRandom());
        return HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private void generateCertificate() throws Exception {
        run("keytool", "-genkeypair", "-alias", "api", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=localhost", "-storetype", "PKCS12",
                "-keystore", keyStore.toString(), "-storepass", "changeit", "-keypass", "changeit",
                "-ext", "SAN=IP:127.0.0.1,DNS:localhost");
        run("keytool", "-exportcert", "-alias", "api", "-keystore", keyStore.toString(),
                "-storepass", "changeit", "-file", certificate.toString());
    }

    private static void run(String tool, String... args) throws Exception {
        String exe = tool + (System.getProperty("os.name", "").toLowerCase().contains("win") ? ".exe" : "");
        Path binary = Path.of(System.getProperty("java.home"), "bin", exe);
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add(binary.toString());
        for (String arg : args) command.add(arg);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "keytool 失败：" + output);
    }
}

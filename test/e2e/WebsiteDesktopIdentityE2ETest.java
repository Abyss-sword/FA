package e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.cloud.api.CloudAccount;
import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiResult;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.session.CloudSessionManager;
import cloud.support.InMemoryTokenStore;
import e2e.support.E2EContext;
import e2e.support.RealBrowserLauncher;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import util.SimpleJson;

/**
 * 3.4-C 官网/桌面身份互通：同一个 Keycloak 账号分别经官网 BFF（真实浏览器 8090）与桌面
 * OIDC（真实浏览器）登录，Cloud Server 必须映射到同一个 FA 账号；官网只使用 HttpOnly
 * Cookie（无 localStorage/sessionStorage/HTML 令牌），登出后回到登录页。
 *
 * <p>要求 {@code FA_E2E=1} 且本地 Keycloak/Cloud Server/官网 BFF 8090 已启动。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class WebsiteDesktopIdentityE2ETest {

    private static final String USER_A = env("FA_E2E_USER_A", "fa.test.a@fitnessanalyzer.example");
    private static final String PASSWORD_A = env("FA_E2E_PASSWORD_A", "FaTestA!2345");
    private static final String WEBSITE = env("FA_WEBSITE_BASE", "http://127.0.0.1:8090");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneId.systemDefault());

    private static E2EContext ctx;
    private static String desktopAccountId;
    private static RealBrowserLauncher.Run desktopBrowserRun;

    @BeforeAll
    static void requireRealEnvironment() {
        assumeTrue("1".equals(System.getenv("FA_E2E")), "FA_E2E != 1，跳过官网/桌面身份互通验收");
        ctx = E2EContext.get();
        assumeTrue(websiteHealth(), "官网 BFF 8090 未就绪，跳过官网/桌面身份互通验收");
    }

    @Test
    @Order(1)
    @DisplayName("桌面真实浏览器登录 → Cloud Server 返回 FA 账号")
    void desktopLoginResolvesCloudAccount() {
        InMemoryTokenStore store = new InMemoryTokenStore();
        RealBrowserLauncher launcher = new RealBrowserLauncher(USER_A, PASSWORD_A, "interop-desktop");
        AtomicReference<AuthorizationResult> result = new AtomicReference<>();
        CloudSessionManager session = E2EContext.retryPortUnavailable(() -> {
            CloudSessionManager manager = CloudSessionManager.configured(ctx.settings, store);
            result.set(manager.signIn(launcher));
            return manager;
        });
        desktopBrowserRun = launcher.run();
        assertNotNull(desktopBrowserRun);
        assertTrue(desktopBrowserRun.ok(), "桌面真实浏览器登录必须成功：" + desktopBrowserRun.error());
        assertTrue(desktopBrowserRun.externalProcessObserved(), "必须观察到外部真实浏览器进程");

        CloudApiClient api = session.cloudApiClient();
        CloudApiResult<CloudAccount> me = api.account();
        assertEquals(200, me.httpStatus(), "GET /v1/accounts/me 必须 200");
        assertTrue(me.isSuccess(), "桌面登录后 Cloud Server 必须返回账号");
        desktopAccountId = me.requireValue().id();
        assertNotNull(desktopAccountId);
        assertFalse(desktopAccountId.isBlank());
        E2EContext.evidence("interop-desktop", "state=AUTHENTICATED user="
                + E2EContext.maskedEmail(USER_A) + " faAccountId=" + desktopAccountId
                + " browser=" + desktopBrowserRun.product());
    }

    @Test
    @Order(2)
    @DisplayName("官网真实浏览器登录同一账号：HttpOnly Cookie、无浏览器令牌、同 FA 账号、登出回登录页")
    void websiteLoginSharesSameFaAccountAndUsesHttpOnlyCookie() {
        assertNotNull(desktopAccountId, "桌面端必须先解析出 FA 账号");
        WebsiteRun website = runWebsiteDriver();
        assertNotNull(website.result(), "官网驱动必须输出结果：" + website.error());
        Map<String, Object> root = website.result();
        assertTrue(Boolean.TRUE.equals(root.get("ok")), "官网真实浏览器流程必须成功：" + root.get("error"));
        Map<String, Object> stages = SimpleJson.asObject(root.get("stages"));
        Map<String, Object> site = SimpleJson.asObject(root.get("website"));
        Map<String, Object> browser = SimpleJson.asObject(root.get("browser"));
        Map<String, Object> screenshots = SimpleJson.asObject(root.get("screenshots"));

        assertTrue(Boolean.TRUE.equals(stages.get("loginPageLoaded")), "必须加载真实 Keycloak 登录页");
        assertTrue(Boolean.TRUE.equals(stages.get("loginSubmitted")), "必须提交真实登录表单");
        assertTrue(Boolean.TRUE.equals(stages.get("accountPageReached")), "登录后必须到达官网账号页");
        assertTrue(Boolean.TRUE.equals(stages.get("sessionAuthenticated")), "官网 /api/session 必须已认证");
        assertTrue(Boolean.TRUE.equals(stages.get("httpOnlySessionCookie")), "官网会话 Cookie 必须 HttpOnly");
        assertTrue(Boolean.TRUE.equals(stages.get("sameSiteLax")), "官网会话 Cookie 必须 SameSite=Lax");
        assertTrue(Boolean.TRUE.equals(stages.get("jsCookieHidden")), "JavaScript 不得读到会话 Cookie");
        assertTrue(Boolean.TRUE.equals(stages.get("noTokenInStorage")), "localStorage/sessionStorage 不得有令牌");
        assertTrue(Boolean.TRUE.equals(stages.get("noTokenInHtml")), "页面/接口响应不得包含令牌");
        assertEquals(200, (int) SimpleJson.number(stages, "meStatus", 0), "官网 /api/me 必须 200");
        String websiteAccountId = SimpleJson.string(site, "accountId");
        assertEquals(desktopAccountId, websiteAccountId,
                "同一 Keycloak 账号经官网与桌面登录必须映射到同一个 FA 账号");
        assertEquals(Boolean.TRUE, stages.get("sameCloudAccount"), "官网账号 id 必须与桌面端一致");
        int logoutApiStatus = (int) SimpleJson.number(stages, "logoutApiStatus", 0);
        int logoutFormStatus = (int) SimpleJson.number(stages, "logoutFormStatus", 0);
        assertTrue(Boolean.TRUE.equals(stages.get("loggedOut")),
                "官网登出后会话必须失效（/api/logout=" + logoutApiStatus
                        + " /logout=" + logoutFormStatus
                        + " origin=" + stages.get("logoutOrigin")
                        + " secFetchSite=" + stages.get("logoutSecFetchSite")
                        + " urlAfterLogout=" + stages.get("urlAfterLogout") + "）");
        assertTrue(Boolean.TRUE.equals(stages.get("backToLogin")), "官网登出后必须回到登录页");

        String executable = SimpleJson.string(browser, "executablePath").toLowerCase(Locale.ROOT);
        assertTrue(executable.endsWith("chrome.exe") || executable.endsWith("msedge.exe"),
                "官网流程必须使用系统 Chrome/Edge：" + executable);
        assertTrue(SimpleJson.string(browser, "product").toLowerCase(Locale.ROOT).contains("chrome"),
                "官网流程浏览器必须是 Chrome/Edge");
        assertTrue(website.externalBrowserObserved(), "Java 必须观察到官网流程的外部浏览器进程");
        assertTrue(website.externalBrowserPid() > 0L);
        Path accountShot = pathOf(SimpleJson.string(screenshots, "account"));
        assertNotNull(accountShot, "必须保留官网账号页截图");
        assertTrue(Files.isRegularFile(accountShot) && sizeOf(accountShot) > 1000L);
        E2EContext.evidence("interop-website", "session=authenticated httpOnly=true sameSite=Lax "
                + "jsCookieHidden=true tokensInStorage=false tokensInHtml=false me=200 "
                + "sameFaAccount=" + websiteAccountId.equals(desktopAccountId)
                + " logout=backToLogin maskedUser=" + SimpleJson.string(site, "maskedEmail"));
    }

    private static WebsiteRun runWebsiteDriver() {
        Path repo = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        Path runDir = repo.resolve("test").resolve("e2e").resolve("evidence").resolve("website")
                .resolve(STAMP.format(Instant.now()) + "-interop");
        Path resultFile = runDir.resolve("website-result.json");
        try {
            Files.createDirectories(runDir);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建官网证据目录", e);
        }
        String node = env("FA_NODE_EXECUTABLE", "node");
        Path script = repo.resolve("test").resolve("e2e").resolve("support").resolve("WebsiteIdentityDriver.cjs");
        assumeTrue(Files.isRegularFile(script), "官网身份驱动脚本不存在");
        ProcessBuilder builder = new ProcessBuilder(node, script.toString());
        builder.directory(repo.toFile());
        builder.redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.put("FA_WEBSITE_BASE", WEBSITE);
        environment.put("FA_BROWSER_USERNAME", USER_A);
        environment.put("FA_BROWSER_PASSWORD", PASSWORD_A);
        environment.put("FA_BROWSER_HEADLESS", "1");
        environment.put("FA_BROWSER_SCREENSHOT_DIR", runDir.toString());
        environment.put("FA_BROWSER_RESULT_FILE", resultFile.toString());
        environment.put("FA_BROWSER_EXPECTED_ACCOUNT_ID", desktopAccountId);
        environment.put("FA_PLAYWRIGHT_MODULES", repo.resolve(".runtime-tmp").resolve("e2e-browser")
                .resolve("node_modules").toString());
        Process process;
        try {
            process = builder.start();
            process.getOutputStream().close();
        } catch (IOException e) {
            throw new IllegalStateException("无法启动官网浏览器驱动", e);
        }
        CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> readQuietly(process.getInputStream()));
        boolean observed = false;
        long observedPid = -1L;
        Path startedFile = runDir.resolve("browser-started.json");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
        while (process.isAlive()) {
            if (!observed) {
                observedPid = observeBrowserProcess(startedFile);
                if (observedPid > 0L) {
                    observed = true;
                } else {
                    var candidate = process.descendants().filter(handle -> {
                        String command = (handle.info().command().orElse("") + " "
                                + handle.info().commandLine().orElse("")).toLowerCase(Locale.ROOT);
                        return (command.contains("chrome.exe") || command.contains("msedge.exe"))
                                && command.contains("fa-e2e-web-chrome-");
                    }).findFirst();
                    if (candidate.isPresent()) {
                        observed = true;
                        observedPid = candidate.get().pid();
                    }
                }
            }
            if (System.nanoTime() > deadline) {
                process.destroyForcibly();
                throw new IllegalStateException("官网浏览器流程超时");
            }
            try {
                Thread.sleep(150L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("官网浏览器流程被中断");
            }
        }
        int exit = process.exitValue();
        String stdout = "";
        try {
            stdout = output.get(10, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            stdout = "";
        }
        Map<String, Object> parsed = null;
        String error = exit == 0 ? null : "driver-exit-" + exit;
        try {
            if (Files.isRegularFile(resultFile)) {
                parsed = SimpleJson.asObject(SimpleJson.parse(
                        Files.readString(resultFile, StandardCharsets.UTF_8)));
            }
        } catch (IOException | RuntimeException e) {
            parsed = null;
            error = "unreadable-result";
        }
        if (parsed != null && error == null && !Boolean.TRUE.equals(parsed.get("ok"))) {
            error = SimpleJson.string(parsed, "error");
        }
        return new WebsiteRun(parsed, observed, observedPid, error);
    }

    /** 读取 Node 在 CDP 连接后写入的浏览器 PID，并用 ProcessHandle 验证真实 OS 进程存活。 */
    private static long observeBrowserProcess(Path startedFile) {
        if (!Files.isRegularFile(startedFile)) {
            return -1L;
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(
                    SimpleJson.parse(Files.readString(startedFile, StandardCharsets.UTF_8)));
            long pid = (long) SimpleJson.number(root, "pid", -1);
            if (pid <= 0L) {
                return -1L;
            }
            var handle = ProcessHandle.of(pid);
            if (handle.isEmpty() || !handle.get().isAlive()) {
                return -1L;
            }
            String command = (handle.get().info().command().orElse("") + " "
                    + handle.get().info().commandLine().orElse("")).toLowerCase(Locale.ROOT);
            if (!command.contains("chrome.exe") && !command.contains("msedge.exe")) {
                return -1L;
            }
            return pid;
        } catch (RuntimeException | IOException e) {
            return -1L;
        }
    }

    private static long sizeOf(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1L;
        }
    }

    private static Path pathOf(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Path path = Path.of(value);
        return Files.isRegularFile(path) ? path : null;
    }

    private static String readQuietly(InputStream stream) {
        try (stream) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static boolean websiteHealth() {
        try {
            HttpResponse<String> response = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5)).build()
                    .send(HttpRequest.newBuilder(URI.create(WEBSITE + "/healthz"))
                            .timeout(Duration.ofSeconds(5)).GET().build(),
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return response.statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private record WebsiteRun(Map<String, Object> result, boolean externalBrowserObserved,
                              long externalBrowserPid, String error) {
    }
}

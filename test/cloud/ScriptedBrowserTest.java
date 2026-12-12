package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.support.FreePorts;
import cloud.support.ScriptedBrowser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import application.cloud.oidc.LoopbackCallbackServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 用最小 HTML 表单服务器验证 ScriptedBrowser 的登录流程（不依赖真实 Keycloak）。 */
class ScriptedBrowserTest {

    private HttpServer idp;
    private ExecutorService executor;
    private LoopbackCallbackServer callback;
    private final Map<String, String> submitted = new ConcurrentHashMap<>();
    private final AtomicBoolean authenticated = new AtomicBoolean(false);
    private int callbackPort;

    @BeforeEach
    void setUp() throws IOException {
        callbackPort = FreePorts.freePort();
        callback = new LoopbackCallbackServer(callbackPort);
        int port = FreePorts.freePort();
        idp = HttpServer.create(new InetSocketAddress(
                InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), 0);
        executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "fake-login-idp");
            thread.setDaemon(true);
            return thread;
        });
        idp.setExecutor(executor);
        idp.createContext("/authorize", exchange -> {
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            if (authenticated.get()) {
                redirect(exchange, "http://127.0.0.1:" + callbackPort + "/callback?code=code-1&state="
                        + encode(query.getOrDefault("state", "")));
            } else {
                redirect(exchange, "/login?state=" + encode(query.getOrDefault("state", "")));
            }
        });
        idp.createContext("/login", exchange -> {
            String state = parseQuery(exchange.getRequestURI().getRawQuery()).getOrDefault("state", "");
            respond(exchange, 200, "<html><head><title>Sign in</title></head><body>"
                    + "<form id=\"kc-form-login\" action=\"/authenticate?state=" + state + "\" method=\"post\">"
                    + "<input type=\"hidden\" name=\"execution\" value=\"exec-1\"/>"
                    + "<input type=\"hidden\" name=\"client_id\" value=\"fitnessanalyzer-desktop\"/>"
                    + "<input id=\"username\" name=\"username\" type=\"text\"/>"
                    + "<input id=\"password\" name=\"password\" type=\"password\"/>"
                    + "<input type=\"submit\" value=\"Sign In\"/>"
                    + "</form></body></html>");
        });
        idp.createContext("/authenticate", exchange -> {
            Map<String, String> form = parseQuery(readBody(exchange));
            submitted.putAll(form);
            String state = parseQuery(exchange.getRequestURI().getRawQuery()).getOrDefault("state", "");
            if ("alice@example.test".equals(form.get("username")) && "secret".equals(form.get("password"))) {
                authenticated.set(true);
                exchange.getResponseHeaders().set("Set-Cookie", "FA_SESSION=ok; Path=/; HttpOnly");
                redirect(exchange, "/authorize?state=" + encode(state));
            } else {
                respond(exchange, 200, "<html><body><div id=\"kc-error-message\">Invalid username or password</div></body></html>");
            }
        });
        idp.start();
        this.port = port;
    }

    private int port;

    @AfterEach
    void tearDown() {
        idp.stop(0);
        executor.shutdownNow();
        callback.close();
    }

    @Test
    void logsInThroughHtmlFormAndReturnsCallback() {
        URI authorize = URI.create("http://127.0.0.1:" + port + "/authorize?response_type=code"
                + "&client_id=fitnessanalyzer-desktop&state=state-1&code_challenge=abc&code_challenge_method=S256");
        URI callbackUri = new ScriptedBrowser("alice@example.test", "secret").login(authorize);
        assertEquals("127.0.0.1", callbackUri.getHost());
        assertEquals("/callback", callbackUri.getPath());
        assertTrue(callbackUri.getQuery().contains("code=code-1"));
        assertTrue(callbackUri.getQuery().contains("state=state-1"));
        assertEquals("alice@example.test", submitted.get("username"));
        assertEquals("secret", submitted.get("password"));
        assertEquals("exec-1", submitted.get("execution"));
    }

    @Test
    void surfacesBadCredentialsAsAuthError() {
        URI authorize = URI.create("http://127.0.0.1:" + port + "/authorize?state=state-2");
        assertThrowsAuthError(() -> new ScriptedBrowser("alice@example.test", "wrong").login(authorize));
    }

    private static void assertThrowsAuthError(org.junit.jupiter.api.function.Executable executable) {
        application.cloud.oidc.CloudAuthException exception = org.junit.jupiter.api.Assertions.assertThrows(
                application.cloud.oidc.CloudAuthException.class, executable);
        assertNotNull(exception.code());
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
        exchange.close();
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream input = exchange.getRequestBody()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> result = new LinkedHashMap<>();
        if (query == null || query.isBlank()) {
            return result;
        }
        for (String pair : query.split("&")) {
            int index = pair.indexOf('=');
            String key = index < 0 ? pair : pair.substring(0, index);
            String value = index < 0 ? "" : pair.substring(index + 1);
            result.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return result;
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

package application.cloud.oidc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 仅绑定 127.0.0.1 的 loopback OAuth 回调服务器（RFC 8252）。
 *
 * <p>生命周期：只接受一次有效回调；成功后第二次回调返回 HTTP 400 且不改变结果。
 * IdP 的 error 回调、取消、超时、state 不匹配（忽略并继续等待）都有明确的行为。</p>
 */
public final class LoopbackCallbackServer implements AutoCloseable {

    /** 回调查询参数（不含原始 URL；toString 不输出 code/state）。 */
    public record Callback(String code, String state, String error, String errorDescription) {

        public boolean isError() {
            return error != null && !error.isBlank();
        }

        @Override
        public String toString() {
            return "Callback{error=" + (isError() ? error : "none") + ", code="
                    + (code == null ? "none" : "***") + "}";
        }
    }

    private static final int RESPONSE_OK = 200;
    private static final int RESPONSE_BAD_REQUEST = 400;
    private static final int RESPONSE_SERVER_ERROR = 500;

    private final String expectedState;
    private final HttpServer server;
    private final ExecutorService executor;
    private final CountDownLatch completed = new CountDownLatch(1);
    private final AtomicBoolean done = new AtomicBoolean(false);
    private final AtomicReference<Callback> callback = new AtomicReference<>();
    private final AtomicReference<CloudAuthException> failure = new AtomicReference<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public LoopbackCallbackServer(int port) {
        this(port, null);
    }

    /**
     * @param expectedState 非 null 时校验回调 state；不匹配返回 400 并继续等待，不改变结果
     */
    public LoopbackCallbackServer(int port, String expectedState) {
        this.expectedState = expectedState;
        if (port <= 0 || port > 65535) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.PORT_UNAVAILABLE,
                    "loopback 回调端口非法");
        }
        try {
            InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
            server = HttpServer.create(new InetSocketAddress(loopback, port), 0);
        } catch (IOException e) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.PORT_UNAVAILABLE,
                    "无法绑定 loopback 回调端口");
        }
        executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "fa-oidc-loopback");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/callback", this::handle);
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    /**
     * 阻塞等待授权回调。
     *
     * @throws OidcTimeoutException       超过 timeout
     * @throws OidcCancelledException     被 {@link #cancel()} 取消
     * @throws OidcAuthorizationException IdP 返回 error 或回调非法
     */
    public Callback await(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        try {
            if (!completed.await(Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS)) {
                close();
                throw new OidcTimeoutException("等待授权回调超时");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            close();
            throw new OidcCancelledException("等待授权回调被中断");
        }
        CloudAuthException error = failure.get();
        if (error != null) {
            throw error;
        }
        Callback result = callback.get();
        if (result == null) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.INVALID_CALLBACK, "没有收到授权回调");
        }
        return result;
    }

    /** 取消等待；之后到达的回调返回 400。 */
    public void cancel() {
        if (done.compareAndSet(false, true)) {
            failure.set(new OidcCancelledException("授权流程已取消"));
            completed.countDown();
        }
        close();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            try {
                server.stop(0);
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (!"/callback".equals(exchange.getRequestURI().getPath())) {
                respond(exchange, 404, "Not Found");
                return;
            }
            if (exchange.getRequestMethod() == null || !"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                respond(exchange, 405, "Method Not Allowed");
                return;
            }
            if (done.get()) {
                // 重复回调：返回 400，绝不覆盖已有结果。
                respond(exchange, RESPONSE_BAD_REQUEST, "Callback already handled.");
                return;
            }
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            String error = query.get("error");
            if (error != null && !error.isBlank()) {
                if (done.compareAndSet(false, true)) {
                    failure.set(new OidcAuthorizationException(CloudAuthErrorCode.AUTHORIZATION_DENIED,
                            "IdP 返回授权错误", error));
                    completed.countDown();
                }
                respond(exchange, RESPONSE_OK, "Authorization was not completed. You can close this window.");
                return;
            }
            String code = query.get("code");
            String state = query.get("state");
            if (code == null || code.isBlank()) {
                respond(exchange, RESPONSE_BAD_REQUEST, "Missing authorization code.");
                return;
            }
            if (state == null || state.isBlank()) {
                respond(exchange, RESPONSE_BAD_REQUEST, "Missing state.");
                return;
            }
            if (expectedState != null && !expectedState.equals(state)) {
                // CSRF 防护：错误的 state 请求被忽略，不完成登录，继续等待正确回调。
                respond(exchange, RESPONSE_BAD_REQUEST, "State mismatch.");
                return;
            }
            Callback value = new Callback(code, state, null, query.get("error_description"));
            if (done.compareAndSet(false, true)) {
                callback.set(value);
                completed.countDown();
                respond(exchange, RESPONSE_OK, "Authorization completed. You can return to FitnessAnalyzer.");
            } else {
                respond(exchange, RESPONSE_BAD_REQUEST, "Callback already handled.");
            }
        } catch (RuntimeException e) {
            if (done.compareAndSet(false, true)) {
                failure.set(new OidcAuthorizationException(CloudAuthErrorCode.INVALID_CALLBACK,
                        "处理授权回调失败"));
                completed.countDown();
            }
            respond(exchange, RESPONSE_SERVER_ERROR, "Internal error.");
        } finally {
            exchange.close();
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return result;
        }
        for (String pair : rawQuery.split("&")) {
            int index = pair.indexOf('=');
            String key = index < 0 ? pair : pair.substring(0, index);
            String value = index < 0 ? "" : pair.substring(index + 1);
            try {
                result.putIfAbsent(URLDecoder.decode(key, StandardCharsets.UTF_8),
                        URLDecoder.decode(value, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
                // 非法编码的参数直接忽略。
            }
        }
        return result;
    }

    private static void respond(HttpExchange exchange, int status, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Pragma", "no-cache");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}

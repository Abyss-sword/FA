package cloud.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * 进程内假 Cloud API：按 METHOD + path 注册 handler，记录 Authorization 头与请求体。
 * 仅绑定 127.0.0.1 随机端口。
 */
public final class FakeCloudApiServer implements AutoCloseable {

    public record Request(String method, String path, String query, String authorization,
                          String deviceKey, String body) {
        @Override
        public String toString() {
            return "Request{" + method + " " + path + "}";
        }
    }

    public record Response(int status, String body, Map<String, String> headers) {

        public static Response json(int status, String body) {
            return new Response(status, body, Map.of("Content-Type", "application/json"));
        }

        public static Response json(int status, String body, String contentType) {
            return new Response(status, body, Map.of("Content-Type", contentType));
        }

        public static Response empty(int status) {
            return new Response(status, "", Map.of());
        }
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final int port;
    private final Map<String, Function<Request, Response>> routes = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    private FakeCloudApiServer() {
        port = FreePorts.freePort();
        try {
            server = HttpServer.create(new InetSocketAddress(
                    InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), 0);
        } catch (IOException e) {
            throw new IllegalStateException("无法启动假 Cloud API", e);
        }
        executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "fake-cloud-api");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeCloudApiServer start() {
        return new FakeCloudApiServer();
    }

    public URI baseUri() {
        return URI.create("http://127.0.0.1:" + port);
    }

    public int port() {
        return port;
    }

    public void route(String method, String path, Function<Request, Response> handler) {
        routes.put(method.toUpperCase() + " " + path, handler);
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    public Request lastRequest() {
        return requests.isEmpty() ? null : requests.get(requests.size() - 1);
    }

    public void clearRequests() {
        requests.clear();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getRawQuery();
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        String deviceKey = exchange.getRequestHeaders().getFirst("X-Device-Key");
        String body = readBody(exchange);
        Request request = new Request(method, path, query, authorization, deviceKey, body);
        requests.add(request);
        Function<Request, Response> handler = routes.get(method.toUpperCase() + " " + path);
        Response response;
        if (handler == null) {
            response = Response.json(404, "{\"code\":\"not_found\",\"message\":\"no route\",\"requestId\":\"req-404\"}");
        } else {
            try {
                response = handler.apply(request);
            } catch (RuntimeException e) {
                response = Response.json(500, "{\"code\":\"internal_error\",\"message\":\"handler failed\"}");
            }
        }
        byte[] bytes = response.body() == null ? new byte[0] : response.body().getBytes(StandardCharsets.UTF_8);
        response.headers().forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
        exchange.getResponseHeaders().set("X-Request-Id", "req-test");
        exchange.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
        exchange.close();
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream input = exchange.getRequestBody()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
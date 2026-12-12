package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.LoopbackCallbackServer;
import application.cloud.oidc.OidcAuthorizationException;
import application.cloud.oidc.OidcCancelledException;
import application.cloud.oidc.OidcTimeoutException;
import cloud.support.FreePorts;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoopbackCallbackServerTest {

    private final List<LoopbackCallbackServer> servers = new ArrayList<>();
    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        executor = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void tearDown() {
        servers.forEach(LoopbackCallbackServer::close);
        executor.shutdownNow();
    }

    @Test
    void acceptsSingleValidCallback() throws Exception {
        LoopbackCallbackServer server = start();
        Future<LoopbackCallbackServer.Callback> future = executor.submit(
                () -> server.await(Duration.ofSeconds(5)));
        assertEquals(200, get(server.port(), "/callback?code=code-1&state=state-1").statusCode());
        LoopbackCallbackServer.Callback callback = future.get(2, TimeUnit.SECONDS);
        assertEquals("code-1", callback.code());
        assertEquals("state-1", callback.state());
        assertTrue(!callback.isError());
        assertEquals(400, get(server.port(), "/callback?code=code-1&state=state-1").statusCode());
    }

    @Test
    void duplicateCallbackReturns400AndDoesNotChangeResult() throws Exception {
        LoopbackCallbackServer server = start();
        Future<LoopbackCallbackServer.Callback> future = executor.submit(
                () -> server.await(Duration.ofSeconds(5)));
        assertEquals(200, get(server.port(), "/callback?code=code-2&state=state-2").statusCode());
        LoopbackCallbackServer.Callback first = future.get(2, TimeUnit.SECONDS);
        HttpResponse<String> duplicate = get(server.port(), "/callback?code=other&state=other");
        assertEquals(400, duplicate.statusCode());
        assertEquals("code-2", first.code());
    }

    @Test
    void providerErrorCompletesWithAuthorizationDenied() throws Exception {
        LoopbackCallbackServer server = start();
        Future<LoopbackCallbackServer.Callback> future = executor.submit(
                () -> server.await(Duration.ofSeconds(5)));
        assertEquals(200, get(server.port(), "/callback?error=access_denied&error_description=user+cancel").statusCode());
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> future.get(2, TimeUnit.SECONDS));
        OidcAuthorizationException exception = assertInstanceOf(OidcAuthorizationException.class,
                failure.getCause());
        assertEquals(CloudAuthErrorCode.AUTHORIZATION_DENIED, exception.code());
        assertEquals("access_denied", exception.providerError());
    }

    @Test
    void cancelUnblocksWaitWithCancelledException() throws Exception {
        LoopbackCallbackServer server = start();
        Future<LoopbackCallbackServer.Callback> future = executor.submit(
                () -> server.await(Duration.ofSeconds(5)));
        server.cancel();
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> future.get(2, TimeUnit.SECONDS));
        assertInstanceOf(OidcCancelledException.class, failure.getCause());
    }

    @Test
    void timeoutClosesServer() {
        LoopbackCallbackServer server = start();
        assertThrows(OidcTimeoutException.class, () -> server.await(Duration.ofMillis(150)));
        // 超时后服务器已关闭，连接被拒绝（get 会包装成 RuntimeException）。
        assertThrows(RuntimeException.class, () -> get(server.port(), "/callback?code=x&state=y"));
    }

    @Test
    void wrongStateIsRejectedButDoesNotComplete() throws Exception {
        LoopbackCallbackServer server = start("right");
        Future<LoopbackCallbackServer.Callback> future = executor.submit(
                () -> server.await(Duration.ofSeconds(5)));
        assertEquals(400, get(server.port(), "/callback?code=code-3&state=wrong").statusCode());
        assertEquals(200, get(server.port(), "/callback?code=code-3&state=right").statusCode());
        LoopbackCallbackServer.Callback callback = future.get(2, TimeUnit.SECONDS);
        assertEquals("right", callback.state());
    }

    @Test
    void missingCodeIsRejected() throws Exception {
        LoopbackCallbackServer server = start();
        Future<LoopbackCallbackServer.Callback> future = executor.submit(
                () -> server.await(Duration.ofSeconds(5)));
        assertEquals(400, get(server.port(), "/callback?state=state-4").statusCode());
        assertEquals(200, get(server.port(), "/callback?code=code-4&state=state-4").statusCode());
        assertEquals("code-4", future.get(2, TimeUnit.SECONDS).code());
    }

    @Test
    void portConflictReportsPortUnavailable() {
        int port = FreePorts.freePort();
        servers.add(new LoopbackCallbackServer(port));
        OidcAuthorizationException exception = assertThrows(OidcAuthorizationException.class,
                () -> new LoopbackCallbackServer(port));
        assertEquals(CloudAuthErrorCode.PORT_UNAVAILABLE, exception.code());
    }

    private LoopbackCallbackServer start() {
        return start(null);
    }

    private LoopbackCallbackServer start(String expectedState) {
        LoopbackCallbackServer server = new LoopbackCallbackServer(FreePorts.freePort(), expectedState);
        servers.add(server);
        return server;
    }

    private static HttpResponse<String> get(int port, String path) {
        try {
            return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}

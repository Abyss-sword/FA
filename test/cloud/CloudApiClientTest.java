package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.api.CloudAccount;
import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiErrorCode;
import application.cloud.api.CloudApiResult;
import application.cloud.api.CloudAuditEvent;
import application.cloud.api.CloudDevice;
import application.cloud.api.CloudEntitlement;
import application.cloud.api.CloudWorkspace;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.session.CloudSessionException;
import cloud.support.FakeCloudApiServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CloudApiClientTest {

    private FakeCloudApiServer server;
    private StubTokenSource tokenSource;
    private CloudApiClient client;

    @BeforeEach
    void setUp() {
        server = FakeCloudApiServer.start();
        tokenSource = new StubTokenSource();
        client = new CloudApiClient(server.baseUri(), tokenSource);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void getsAccountWithBearerToken() {
        server.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"acc-1\",\"email\":\"a@example.test\",\"displayName\":\"Alice\",\"status\":\"ACTIVE\"}"));
        CloudApiResult<CloudAccount> result = client.account();
        assertTrue(result.isSuccess());
        assertEquals("acc-1", result.value().id());
        assertEquals("Alice", result.value().displayName());
        assertEquals("Bearer token-1", server.lastRequest().authorization());
        assertEquals("/v1/accounts/me", server.lastRequest().path());
    }

    @Test
    void patchesDisplayName() {
        server.route("PATCH", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"acc-1\",\"displayName\":\"New Name\"}"));
        CloudApiResult<CloudAccount> result = client.updateDisplayName("New Name");
        assertTrue(result.isSuccess());
        FakeCloudApiServer.Request request = server.lastRequest();
        assertEquals("PATCH", request.method());
        assertTrue(request.body().contains("\"displayName\":\"New Name\""));
    }

    @Test
    void workspaceListRegisterGetAndUnbind() {
        server.route("GET", "/v1/workspaces", request -> FakeCloudApiServer.Response.json(200,
                "{\"items\":[{\"id\":\"ws-srv-1\",\"clientWorkspaceId\":\"ws-local-1\","
                        + "\"displayName\":\"Home\",\"schemaVersion\":20,\"state\":\"ACTIVE\",\"role\":\"OWNER\"}]}"));
        server.route("POST", "/v1/workspaces", request -> FakeCloudApiServer.Response.json(201,
                "{\"id\":\"ws-srv-2\",\"clientWorkspaceId\":\"ws-local-2\",\"displayName\":\"Gym\","
                        + "\"schemaVersion\":20,\"state\":\"ACTIVE\",\"role\":\"OWNER\"}"));
        server.route("GET", "/v1/workspaces/ws-srv-2", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"ws-srv-2\",\"displayName\":\"Gym\",\"state\":\"ACTIVE\"}"));
        server.route("DELETE", "/v1/workspaces/ws-srv-2/binding", request -> FakeCloudApiServer.Response.empty(204));

        List<CloudWorkspace> workspaces = client.listWorkspaces().requireValue();
        assertEquals(1, workspaces.size());
        assertEquals("ws-local-1", workspaces.get(0).clientWorkspaceId());
        assertEquals(20, workspaces.get(0).schemaVersion());

        CloudWorkspace created = client.registerWorkspace("ws-local-2", "Gym", 20).requireValue();
        assertEquals("ws-srv-2", created.id());
        assertTrue(server.lastRequest().body().contains("\"clientWorkspaceId\":\"ws-local-2\""));
        assertTrue(server.lastRequest().body().contains("\"schemaVersion\":20"));

        assertEquals("Gym", client.getWorkspace("ws-srv-2").requireValue().displayName());
        CloudApiResult<Void> unbind = client.unbindWorkspace("ws-srv-2");
        assertTrue(unbind.isSuccess());
        assertEquals(204, unbind.httpStatus());
    }

    @Test
    void devicesEntitlementsAndAudit() {
        server.route("GET", "/v1/workspaces/ws-1/devices", request -> FakeCloudApiServer.Response.json(200,
                "{\"items\":[{\"id\":\"dev-1\",\"deviceKey\":\"dev-key-1\",\"workspaceId\":\"ws-1\","
                        + "\"name\":\"PC\",\"platform\":\"WINDOWS\",\"state\":\"ACTIVE\"}]}"));
        server.route("POST", "/v1/workspaces/ws-1/devices", request -> FakeCloudApiServer.Response.json(201,
                "{\"deviceId\":\"dev-2\",\"deviceKey\":\"dev-key-1\",\"sessionId\":\"sess-1\","
                        + "\"workspaceId\":\"ws-1\",\"name\":\"Laptop\",\"platform\":\"WINDOWS\","
                        + "\"state\":\"ACTIVE\"}"));
        server.route("DELETE", "/v1/workspaces/ws-1/devices/dev-2",
                request -> FakeCloudApiServer.Response.empty(204));
        server.route("GET", "/v1/workspaces/ws-1/entitlements", request -> FakeCloudApiServer.Response.json(200,
                "{\"items\":[{\"feature\":\"cloud_sync\",\"status\":\"ACTIVE\",\"source\":\"SUBSCRIPTION\"}]}"));
        server.route("GET", "/v1/accounts/me/audit", request -> FakeCloudApiServer.Response.json(200,
                "{\"items\":[{\"id\":\"ev-1\",\"action\":\"LOGIN\",\"actor\":\"acc-1\","
                        + "\"occurredAt\":\"2026-12-05T00:00:00Z\"}],\"total\":1}"));

        CloudApiClient keyed = client.withDeviceKey("dev-key-1");
        List<CloudDevice> devices = keyed.listDevices("ws-1").requireValue();
        assertEquals("PC", devices.get(0).name());
        assertEquals("dev-key-1", devices.get(0).deviceKey());
        assertEquals("dev-key-1", server.lastRequest().deviceKey());
        CloudDevice registered = keyed.registerDevice("ws-1", "Laptop", "WINDOWS").requireValue();
        assertEquals("dev-2", registered.id());
        assertEquals("sess-1", registered.sessionId());
        assertTrue(server.lastRequest().body().contains("\"deviceKey\":\"dev-key-1\""));
        assertEquals("dev-key-1", server.lastRequest().deviceKey(),
                "registration also sends the stable device key header uniformly");
        assertTrue(keyed.revokeDevice("ws-1", "dev-2").isSuccess());
        assertEquals("dev-key-1", server.lastRequest().deviceKey());
        List<CloudEntitlement> entitlements = keyed.listEntitlements("ws-1").requireValue();
        assertEquals("cloud_sync", entitlements.get(0).feature());
        assertEquals("dev-key-1", server.lastRequest().deviceKey());
        List<CloudAuditEvent> audit = client.auditEvents(20, 5).requireValue();
        assertEquals("LOGIN", audit.get(0).action());
        assertEquals("limit=20&offset=5", server.lastRequest().query());
        assertNull(server.lastRequest().deviceKey(), "account-level audit does not need a device");
    }

    @Test
    void deviceKeySourceIsResolvedPerWorkspaceRequest() {
        server.route("GET", "/v1/workspaces/ws-1/devices", request -> FakeCloudApiServer.Response.json(200,
                "{\"items\":[]}"));
        AtomicReference<String> current = new AtomicReference<>("dev-key-a");
        CloudApiClient keyed = client.withDeviceKeySource(current::get);

        assertTrue(keyed.listDevices("ws-1").isSuccess());
        assertEquals("dev-key-a", server.lastRequest().deviceKey());
        current.set("dev-key-b");
        assertTrue(keyed.listDevices("ws-1").isSuccess());
        assertEquals("dev-key-b", server.lastRequest().deviceKey());
        assertNull(client.deviceKey(), "withDeviceKeySource must not mutate the original client");
    }

    @Test
    void workspaceCallsWithoutDeviceKeyKeepLegacyWireFormatUntilServerRejects() {
        server.route("GET", "/v1/workspaces/ws-1", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"ws-1\"}"));
        server.route("DELETE", "/v1/workspaces/ws-1/binding",
                request -> FakeCloudApiServer.Response.empty(204));
        assertTrue(client.getWorkspace("ws-1").isSuccess());
        assertNull(server.lastRequest().deviceKey());
        assertTrue(client.unbindWorkspace("ws-1").isSuccess());
        assertNull(server.lastRequest().deviceKey());
    }

    @Test
    void explicitDeviceKeyForRegistrationTravelsInBody() {
        server.route("POST", "/v1/workspaces/ws-1/devices", request -> FakeCloudApiServer.Response.json(201,
                "{\"deviceId\":\"dev-9\",\"deviceKey\":\"explicit-key\",\"sessionId\":\"sess-9\","
                        + "\"state\":\"ACTIVE\"}"));
        CloudDevice device = client.registerDevice("ws-1", "explicit-key", "Laptop", "WINDOWS")
                .requireValue();
        assertEquals("dev-9", device.id());
        assertTrue(server.lastRequest().body().contains("\"deviceKey\":\"explicit-key\""));
        assertNull(server.lastRequest().deviceKey());
    }

    @Test
    void refreshesOnceOn401AndRetries() {
        AtomicInteger calls = new AtomicInteger();
        server.route("GET", "/v1/accounts/me", request -> {
            if (calls.getAndIncrement() == 0) {
                return FakeCloudApiServer.Response.json(401,
                        "{\"code\":\"unauthenticated\",\"message\":\"expired\",\"requestId\":\"req-1\"}");
            }
            return FakeCloudApiServer.Response.json(200, "{\"id\":\"acc-1\",\"status\":\"ACTIVE\"}");
        });
        CloudApiResult<CloudAccount> result = client.account();
        assertTrue(result.isSuccess());
        assertEquals(2, server.requests().size());
        assertEquals("Bearer token-1", server.requests().get(0).authorization());
        assertEquals("Bearer token-2", server.requests().get(1).authorization());
        assertEquals(List.of(false, true), tokenSource.forces);
    }

    @Test
    void second401IsUnauthorizedAndStopsRetrying() {
        server.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(401,
                "{\"code\":\"unauthenticated\",\"message\":\"still expired\"}"));
        CloudApiResult<CloudAccount> result = client.account();
        assertTrue(result.isFailure());
        assertEquals(CloudApiErrorCode.UNAUTHORIZED, result.error().code());
        assertEquals(2, server.requests().size());
    }

    @Test
    void forbiddenMapsToForbidden() {
        server.route("GET", "/v1/workspaces/ws-1", request -> FakeCloudApiServer.Response.json(403,
                "{\"code\":\"workspace_forbidden\",\"message\":\"not a member\",\"requestId\":\"req-403\"}"));
        CloudApiResult<CloudWorkspace> result = client.getWorkspace("ws-1");
        assertEquals(CloudApiErrorCode.FORBIDDEN, result.error().code());
        assertEquals("workspace_forbidden", result.error().problemCode());
        assertEquals("req-403", result.error().requestId());
    }

    @Test
    void conflictMapsToConflict() {
        server.route("POST", "/v1/workspaces", request -> FakeCloudApiServer.Response.json(409,
                "{\"code\":\"workspace_conflict\",\"message\":\"taken\"}"));
        CloudApiResult<CloudWorkspace> result = client.registerWorkspace("ws-local", "Home", 20);
        assertEquals(CloudApiErrorCode.CONFLICT, result.error().code());
        assertEquals("workspace_conflict", result.error().problemCode());
    }

    @Test
    void serverErrorMapsToServiceUnavailableAndNotifiesListener() {
        AtomicReference<CloudApiErrorCode> notified = new AtomicReference<>();
        CloudApiClient listening = new CloudApiClient(server.baseUri(), tokenSource,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                        .followRedirects(HttpClient.Redirect.NEVER).build(),
                Duration.ofSeconds(2), CloudApiClient.CLIENT_VERSION, notified::set);
        server.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(503,
                "{\"code\":\"service_unavailable\",\"message\":\"down\"}"));
        CloudApiResult<CloudAccount> result = listening.account();
        assertEquals(CloudApiErrorCode.SERVICE_UNAVAILABLE, result.error().code());
        assertEquals(CloudApiErrorCode.SERVICE_UNAVAILABLE, notified.get());
    }

    @Test
    void networkFailureIsReturnedNotThrown() {
        server.close();
        CloudApiResult<CloudAccount> result = client.account();
        assertTrue(result.isFailure());
        assertEquals(CloudApiErrorCode.NETWORK_ERROR, result.error().code());
        assertNull(result.value());
    }

    @Test
    void invalidJsonBecomesInvalidResponse() {
        server.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(200, "not-json"));
        CloudApiResult<CloudAccount> result = client.account();
        assertEquals(CloudApiErrorCode.INVALID_RESPONSE, result.error().code());
    }

    @Test
    void tokenSourceFailureMapsToUnauthorizedWithoutHttp() {
        CloudApiClient failing = new CloudApiClient(server.baseUri(),
                force -> {
                    throw new CloudSessionException(CloudAuthErrorCode.NOT_AUTHENTICATED, "not logged in");
                });
        CloudApiResult<CloudAccount> result = failing.account();
        assertEquals(CloudApiErrorCode.UNAUTHORIZED, result.error().code());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void rejectsPlainHttpNonLoopbackBaseUrl() {
        assertThrows(IllegalArgumentException.class,
                () -> new CloudApiClient(URI.create("http://api.example.test"), tokenSource));
        assertThrows(IllegalArgumentException.class,
                () -> new CloudApiClient(URI.create("ftp://127.0.0.1"), tokenSource));
    }

    @Test
    void baseUrlWithV1SuffixIsNotDuplicated() {
        server.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"acc-1\"}"));
        CloudApiClient withV1 = new CloudApiClient(URI.create(server.baseUri() + "/v1"), tokenSource);
        assertTrue(withV1.account().isSuccess());
        assertEquals("/v1/accounts/me", server.lastRequest().path());
        CloudApiClient withSlash = new CloudApiClient(URI.create(server.baseUri() + "/"), tokenSource);
        assertTrue(withSlash.account().isSuccess());
        assertEquals("/v1/accounts/me", server.lastRequest().path());
    }

    @Test
    void acceptsNullOptionalFieldsInAccountJson() {
        server.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"acc-1\",\"displayName\":null,\"email\":null}"));
        CloudApiResult<CloudAccount> result = client.account();
        assertTrue(result.isSuccess());
        assertEquals("acc-1", result.value().id());
        assertNull(result.value().displayName());
    }

    @Test
    void auditListAcceptsBareArray() {
        server.route("GET", "/v1/accounts/me/audit", request -> FakeCloudApiServer.Response.json(200,
                "[{\"id\":\"ev-2\",\"action\":\"LOGOUT\"}]"));
        List<CloudAuditEvent> events = client.auditEvents(10, 0).requireValue();
        assertEquals("LOGOUT", events.get(0).action());
    }

    @Test
    void errorToStringDoesNotLeakRequestDetails() {
        server.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(500,
                "{\"code\":\"internal_error\",\"message\":\"boom\"}"));
        CloudApiResult<CloudAccount> result = client.account();
        assertFalse(result.toString().contains("Bearer"));
        assertFalse(result.toString().contains("token-1"));
    }

    private static final class StubTokenSource implements CloudApiClient.AccessTokenSource {
        private final List<Boolean> forces = new CopyOnWriteArrayList<>();
        private volatile String token = "token-1";

        @Override
        public CloudApiClient.Lease acquire(boolean forceRefresh) {
            forces.add(forceRefresh);
            if (forceRefresh) {
                token = "token-2";
            }
            return new CloudApiClient.Lease("account-key", token, 4_000_000_000L);
        }
    }
}
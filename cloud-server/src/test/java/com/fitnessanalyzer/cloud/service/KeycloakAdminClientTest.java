package com.fitnessanalyzer.cloud.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.config.KeycloakAdminProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Keycloak Admin client behaviour against a local stub HTTP server (no real IdP). */
class KeycloakAdminClientTest {

    private FakeKeycloak keycloak;
    private KeycloakAdminProperties properties;

    @BeforeEach
    void setUp() throws IOException {
        keycloak = new FakeKeycloak();
        properties = new KeycloakAdminProperties();
        properties.setBaseUrl("http://127.0.0.1:" + keycloak.port());
        properties.setRealm("fitnessanalyzer");
        properties.setClientId("fitnessanalyzer-device-admin");
        properties.setClientSecret("test-secret");
        properties.setTimeoutSeconds(2);
    }

    @AfterEach
    void tearDown() {
        keycloak.close();
    }

    private KeycloakAdminClient client() {
        return new KeycloakAdminClient(properties, new ObjectMapper());
    }

    @Test
    void missingConfigurationFailsWithoutNetwork() {
        properties.setClientSecret("");
        assertThatThrownBy(() -> client().terminateSession("sid-1"))
                .isInstanceOfSatisfying(KeycloakAdminException.class,
                        ex -> assertThat(ex.reason()).isEqualTo(KeycloakAdminException.Reason.NOT_CONFIGURED));
        assertThat(keycloak.tokenCalls()).isZero();
        assertThat(keycloak.deletedPaths()).isEmpty();
    }

    @Test
    void terminatesSessionWithServiceAccountTokenAndCachesIt() {
        KeycloakAdminClient client = client();
        client.terminateSession("sid-1");
        client.terminateSession("sid-2");

        assertThat(keycloak.tokenCalls()).isEqualTo(1);
        assertThat(keycloak.deletedPaths()).containsExactly(
                "/admin/realms/fitnessanalyzer/sessions/sid-1",
                "/admin/realms/fitnessanalyzer/sessions/sid-2");
        assertThat(keycloak.authorizations()).containsOnly("Bearer admin-token");
        assertThat(keycloak.tokenBodies().get(0))
                .contains("grant_type=client_credentials")
                .contains("client_id=fitnessanalyzer-device-admin")
                .contains("client_secret=test-secret");
    }

    @Test
    void alreadyTerminatedSessionIsConverged() {
        keycloak.deleteStatus = 404;
        client().terminateSession("sid-gone");
        assertThat(keycloak.deletedPaths()).hasSize(1);
    }

    @Test
    void serverErrorFailsRevocation() {
        keycloak.deleteStatus = 500;
        assertThatThrownBy(() -> client().terminateSession("sid-1"))
                .isInstanceOfSatisfying(KeycloakAdminException.class, ex -> {
                    assertThat(ex.reason()).isEqualTo(KeycloakAdminException.Reason.SERVER_ERROR);
                    assertThat(ex.statusCode()).isEqualTo(500);
                });
    }

    @Test
    void forbiddenAdminCallFailsRevocation() {
        keycloak.deleteStatus = 403;
        assertThatThrownBy(() -> client().terminateSession("sid-1"))
                .isInstanceOfSatisfying(KeycloakAdminException.class,
                        ex -> assertThat(ex.reason())
                                .isEqualTo(KeycloakAdminException.Reason.UNAUTHORIZED));
    }

    @Test
    void expiredAdminTokenIsRefreshedOnce() {
        keycloak.deleteStatuses.add(401);
        client().terminateSession("sid-1");
        assertThat(keycloak.tokenCalls()).isEqualTo(2);
        assertThat(keycloak.deletedPaths()).hasSize(2);
    }

    @Test
    void badAdminCredentialsFailBeforeDelete() {
        keycloak.tokenStatus = 401;
        assertThatThrownBy(() -> client().terminateSession("sid-1"))
                .isInstanceOfSatisfying(KeycloakAdminException.class,
                        ex -> assertThat(ex.reason())
                                .isEqualTo(KeycloakAdminException.Reason.UNAUTHORIZED));
        assertThat(keycloak.deletedPaths()).isEmpty();
    }

    @Test
    void offlineKeycloakFailsWithNetworkReason() {
        keycloak.close();
        assertThatThrownBy(() -> client().terminateSession("sid-1"))
                .isInstanceOfSatisfying(KeycloakAdminException.class,
                        ex -> assertThat(ex.reason()).isEqualTo(KeycloakAdminException.Reason.NETWORK));
    }

    @Test
    void rejectsBlankSessionId() {
        assertThatThrownBy(() -> client().terminateSession(" "))
                .isInstanceOfSatisfying(KeycloakAdminException.class,
                        ex -> assertThat(ex.reason())
                                .isEqualTo(KeycloakAdminException.Reason.INVALID_RESPONSE));
    }

    private static final class FakeKeycloak implements AutoCloseable {

        private final HttpServer server;
        private final AtomicInteger tokenCalls = new AtomicInteger();
        private final List<String> tokenBodies = new CopyOnWriteArrayList<>();
        private final List<String> deletedPaths = new CopyOnWriteArrayList<>();
        private final List<String> authorizations = new CopyOnWriteArrayList<>();
        private final List<Integer> deleteStatuses = new CopyOnWriteArrayList<>();
        private volatile int deleteStatus = 204;
        private volatile int tokenStatus = 200;

        FakeKeycloak() throws IOException {
            server = HttpServer.create(new InetSocketAddress(
                    InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        int port() {
            return server.getAddress().getPort();
        }

        int tokenCalls() {
            return tokenCalls.get();
        }

        List<String> tokenBodies() {
            return List.copyOf(tokenBodies);
        }

        List<String> deletedPaths() {
            return List.copyOf(deletedPaths);
        }

        List<String> authorizations() {
            return List.copyOf(authorizations);
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String body = readBody(exchange);
            int status;
            String response = "";
            if (path.endsWith("/protocol/openid-connect/token")) {
                tokenCalls.incrementAndGet();
                tokenBodies.add(body);
                status = tokenStatus;
                if (status == 200) {
                    response = "{\"access_token\":\"admin-token\",\"expires_in\":300}";
                } else {
                    response = "{\"error\":\"unauthorized_client\"}";
                }
            } else if ("DELETE".equals(exchange.getRequestMethod())) {
                deletedPaths.add(path);
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                if (authorization != null) {
                    authorizations.add(authorization);
                }
                status = deleteStatuses.isEmpty() ? deleteStatus : deleteStatuses.remove(0);
            } else {
                status = 404;
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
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

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
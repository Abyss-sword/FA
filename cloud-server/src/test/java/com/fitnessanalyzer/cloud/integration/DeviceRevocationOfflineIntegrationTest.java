package com.fitnessanalyzer.cloud.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Real Keycloak + PostgreSQL integration test for the offline-revocation failure path.
 *
 * <p>The Spring context points the Keycloak admin client at an unreachable localhost
 * port, so revoking an ACTIVE device cannot terminate the real IdP session. The 3.4-D
 * contract is fail-closed: the local denial is committed before the IdP call, the device
 * and its sessions enter REVOKING, and every business request from that sid is rejected
 * (403) even though the IdP never confirmed the revocation. The API must report 503
 * {@code device_revoke_failed} rather than pretending the revocation succeeded, and the
 * tombstoned sid cannot be used to retry the revocation.</p>
 */
@Tag("integration")
@EnabledIfEnvironmentVariable(named = "FA_CLOUD_IT", matches = "1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "fa.keycloak-admin.base-url=http://127.0.0.1:1")
class DeviceRevocationOfflineIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void offlineAdminFailureDoesNotFakeRevocation() throws Exception {
        String issuer = env("FA_OIDC_ISSUER_URI", "http://127.0.0.1:8180/realms/fitnessanalyzer");
        String clientId = env("FA_TEST_CLIENT_ID", "fitnessanalyzer-desktop");
        String token = passwordToken(issuer, clientId,
                env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));

        assertThat(call(HttpMethod.GET, "/v1/accounts/me", token, null, null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> workspaceBody = new LinkedHashMap<>();
        workspaceBody.put("clientWorkspaceId", "it-offline-" + UUID.randomUUID());
        workspaceBody.put("displayName", "Offline Revoke IT");
        workspaceBody.put("schemaVersion", 1);
        ResponseEntity<String> workspace = call(HttpMethod.POST, "/v1/workspaces", token,
                null, MAPPER.writeValueAsString(workspaceBody));
        assertThat(workspace.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID workspaceId = UUID.fromString(MAPPER.readTree(workspace.getBody())
                .get("id").asText());

        String deviceKey = UUID.randomUUID().toString();
        Map<String, Object> deviceBody = new LinkedHashMap<>();
        deviceBody.put("deviceKey", deviceKey);
        deviceBody.put("name", "Offline Device");
        deviceBody.put("platform", "WINDOWS");
        ResponseEntity<String> device = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", token, null,
                MAPPER.writeValueAsString(deviceBody));
        assertThat(device.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID deviceId = UUID.fromString(MAPPER.readTree(device.getBody())
                .get("deviceId").asText());

        ResponseEntity<String> revoke = call(HttpMethod.DELETE,
                "/v1/workspaces/" + workspaceId + "/devices/" + deviceId, token, null, null);
        assertThat(revoke.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(MAPPER.readTree(revoke.getBody()).get("code").asText())
                .isEqualTo("device_revoke_failed");

        // Fail-closed: the local denial is already committed, so the device/session are
        // REVOKING and the guard is REVOKING even though the IdP never confirmed anything.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM fa_device WHERE id = ?", String.class, deviceId))
                .isEqualTo("REVOKING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM fa_device_session WHERE device_id = ?", String.class, deviceId))
                .isEqualTo("REVOKING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM fa_idp_session_guard WHERE sid = ? AND state = 'REVOKING'",
                Integer.class, sidOf(token))).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT attempts FROM fa_idp_session_guard WHERE sid = ?",
                Integer.class, sidOf(token))).isGreaterThanOrEqualTo(1);

        // Business access through this sid is denied while the IdP is unavailable, on
        // the workspace endpoint and on the account endpoint alike.
        assertThat(call(HttpMethod.GET, "/v1/workspaces/" + workspaceId, token, deviceKey, null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(HttpMethod.GET, "/v1/accounts/me", token, null, null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // The sid is now tombstoned, so even a revocation retry through this token is
        // rejected; convergence is owned by the durable outbox, not by a revoked session.
        ResponseEntity<String> retry = call(HttpMethod.DELETE,
                "/v1/workspaces/" + workspaceId + "/devices/" + deviceId, token, null, null);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(MAPPER.readTree(retry.getBody()).get("code").asText())
                .isEqualTo("device_not_active");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM fa_device WHERE id = ?", String.class, deviceId))
                .isEqualTo("REVOKING");
    }

    private ResponseEntity<String> call(HttpMethod method, String path, String token,
            String deviceKey, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (deviceKey != null) {
            headers.set("X-Device-Key", deviceKey);
        }
        HttpEntity<String> entity;
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
            entity = new HttpEntity<>(body, headers);
        } else {
            entity = new HttpEntity<>(headers);
        }
        return rest.exchange("http://127.0.0.1:" + port + path, method, entity, String.class);
    }

    private static String sidOf(String accessToken) {
        String payload = new String(Base64.getUrlDecoder().decode(accessToken.split("\\.")[1]),
                StandardCharsets.UTF_8);
        try {
            return MAPPER.readTree(payload).path("sid").asText();
        } catch (Exception ex) {
            throw new IllegalStateException("unable to read sid from token", ex);
        }
    }

    private static String passwordToken(String issuer, String clientId, String username,
            String password) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "password");
        form.put("client_id", clientId);
        form.put("username", username);
        form.put("password", password);
        form.put("scope", "openid profile email");
        try {
            StringBuilder body = new StringBuilder();
            form.forEach((key, value) -> {
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append(URLEncoder.encode(key, StandardCharsets.UTF_8)).append('=')
                        .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            });
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create(issuer + "/protocol/openid-connect/token"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(),
                            StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("token endpoint returned " + response.statusCode()
                        + " for " + username + ": " + response.body());
            }
            JsonNode node = MAPPER.readTree(response.body());
            return node.path("access_token").asText();
        } catch (Exception ex) {
            throw new IllegalStateException("unable to obtain a real Keycloak token", ex);
        }
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
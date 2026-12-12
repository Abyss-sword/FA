package com.fitnessanalyzer.cloud.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * Real Keycloak 26.8.2 + PostgreSQL integration test for device sessions and revocation.
 *
 * <p>Disabled by default; runs with {@code FA_CLOUD_IT=1}. It uses two real Keycloak users
 * (A/B), two logins of account A, and the real Keycloak Admin API configured through
 * {@code scripts/dev/Configure-DeviceAdmin.ps1} to prove that revoking a device terminates
 * the IdP session (refresh becomes {@code invalid_grant}), rejects further workspace calls
 * with 403 {@code device_not_active}, and leaves the account's other devices working.</p>
 */
@Tag("integration")
@EnabledIfEnvironmentVariable(named = "FA_CLOUD_IT", matches = "1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CloudApiIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(CloudApiIntegrationTest.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    private static String issuer;
    private static String clientId;
    private static Login loginA1;
    private static Login loginA2;
    private static Login loginB;
    private static Login loginA1b;
    private static String adminBase;
    private static UUID accountAId;
    private static UUID accountBId;
    private static UUID workspaceId;
    private static UUID workspaceBId;
    private static UUID deviceA1Id;
    private static String deviceA1Key;
    private static UUID sessionA1Id;
    private static UUID deviceA2Id;
    private static String deviceA2Key;
    private static UUID deviceBId;
    private static String deviceBKey;

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void acquireRealTokens() {
        issuer = env("FA_OIDC_ISSUER_URI", "http://127.0.0.1:8180/realms/fitnessanalyzer");
        clientId = env("FA_TEST_CLIENT_ID", "fitnessanalyzer-desktop");
        int realms = issuer.indexOf("/realms/");
        adminBase = realms > 0 ? issuer.substring(0, realms) : issuer;
        loginA1 = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        loginA2 = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        loginB = login(env("FA_TEST_USER_B", "fa.test.b@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_B", "FaTestB!2345"));
        log.info("Acquired real Keycloak logins: A1 sid={}, A2 sid={}, B sid={}",
                loginA1.sid(), loginA2.sid(), loginB.sid());
    }

    @Test
    @Order(1)
    void flywayMigrationsIncludeDeviceSessions() {
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        Integer tables = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name LIKE 'fa_%'
                """, Integer.class);
        assertThat(tables).isNotNull().isGreaterThanOrEqualTo(8);
        Integer keyColumn = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'fa_device'
                  AND column_name = 'device_key' AND is_nullable = 'NO'
                """, Integer.class);
        assertThat(keyColumn).isEqualTo(1);
        Integer sessionColumns = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'fa_device_session'
                  AND column_name IN ('device_id','account_id','workspace_id','idp_sid','subject',
                                      'state','created_at','last_seen_at','expires_at',
                                      'revoked_at','reason')
                """, Integer.class);
        assertThat(sessionColumns).isEqualTo(11);
    }

    @Test
    @Order(2)
    void realTokensProvisionTwoDistinctServerSideAccounts() throws Exception {
        ResponseEntity<String> meA = call(HttpMethod.GET, "/v1/accounts/me", loginA1.accessToken());
        assertThat(meA.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(meA.getHeaders().getFirst("X-Request-Id")).isNotBlank();
        JsonNode bodyA = MAPPER.readTree(meA.getBody());
        accountAId = UUID.fromString(bodyA.get("id").asText());
        assertThat(bodyA.get("status").asText()).isEqualTo("ACTIVE");

        ResponseEntity<String> meB = call(HttpMethod.GET, "/v1/accounts/me", loginB.accessToken());
        assertThat(meB.getStatusCode()).isEqualTo(HttpStatus.OK);
        accountBId = UUID.fromString(MAPPER.readTree(meB.getBody()).get("id").asText());
        assertThat(accountBId).isNotEqualTo(accountAId);

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("displayName", "Account A (IT)");
        patch.put("accountId", accountBId.toString());
        ResponseEntity<String> patched = call(HttpMethod.PATCH, "/v1/accounts/me",
                loginA1.accessToken(), MAPPER.writeValueAsString(patch));
        assertThat(patched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(MAPPER.readTree(patched.getBody()).get("id").asText())
                .isEqualTo(accountAId.toString());
    }

    @Test
    @Order(3)
    void missingOrInvalidTokenIs401() throws Exception {
        ResponseEntity<String> anonymous = call(HttpMethod.GET, "/v1/accounts/me", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(MAPPER.readTree(anonymous.getBody()).get("code").asText())
                .isEqualTo("unauthenticated");
        ResponseEntity<String> invalid = call(HttpMethod.GET, "/v1/accounts/me", "not-a-jwt");
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @Order(4)
    void workspaceDeviceRegistrationAndDeviceHeaderEnforcement() throws Exception {
        String clientWorkspaceId = "it-ws-" + UUID.randomUUID();
        deviceA1Key = UUID.randomUUID().toString();
        deviceA2Key = UUID.randomUUID().toString();

        Map<String, Object> registerBody = new LinkedHashMap<>();
        registerBody.put("clientWorkspaceId", clientWorkspaceId);
        registerBody.put("displayName", "IT Workspace");
        registerBody.put("schemaVersion", 1);
        registerBody.put("accountId", accountBId.toString());
        registerBody.put("ownerAccountId", accountBId.toString());
        registerBody.put("role", "OWNER");
        ResponseEntity<String> created = call(HttpMethod.POST, "/v1/workspaces",
                loginA1.accessToken(), MAPPER.writeValueAsString(registerBody));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode createdBody = MAPPER.readTree(created.getBody());
        workspaceId = UUID.fromString(createdBody.get("id").asText());
        assertThat(createdBody.get("role").asText()).isEqualTo("OWNER");

        ResponseEntity<String> repeat = call(HttpMethod.POST, "/v1/workspaces",
                loginA1.accessToken(), MAPPER.writeValueAsString(registerBody));
        assertThat(repeat.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(MAPPER.readTree(repeat.getBody()).get("id").asText())
                .isEqualTo(workspaceId.toString());

        assertThat(call(HttpMethod.GET, "/v1/accounts/me", loginA1.accessToken())
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> deviceA1Body = new LinkedHashMap<>();
        deviceA1Body.put("deviceKey", deviceA1Key);
        deviceA1Body.put("name", "A1 Desktop");
        deviceA1Body.put("platform", "WINDOWS");
        deviceA1Body.put("accountId", accountBId.toString());
        deviceA1Body.put("role", "OWNER");
        String deviceA1Json = MAPPER.writeValueAsString(deviceA1Body);
        ResponseEntity<String> createdA1 = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", loginA1.accessToken(), deviceA1Json);
        assertThat(createdA1.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode deviceA1 = MAPPER.readTree(createdA1.getBody());
        deviceA1Id = UUID.fromString(deviceA1.get("deviceId").asText());
        sessionA1Id = UUID.fromString(deviceA1.get("sessionId").asText());
        assertThat(deviceA1.get("deviceKey").asText()).isEqualTo(deviceA1Key);
        assertThat(deviceA1.get("state").asText()).isEqualTo("ACTIVE");
        assertThat(deviceA1.get("deviceCreated").asBoolean()).isTrue();

        ResponseEntity<String> repeatA1 = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", loginA1.accessToken(), deviceA1Json);
        assertThat(repeatA1.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode repeatNode = MAPPER.readTree(repeatA1.getBody());
        assertThat(repeatNode.get("deviceId").asText()).isEqualTo(deviceA1Id.toString());
        assertThat(repeatNode.get("sessionId").asText()).isEqualTo(sessionA1Id.toString());

        loginA1b = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        ResponseEntity<String> sessionA1b = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", loginA1b.accessToken(), deviceA1Json);
        assertThat(sessionA1b.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode sessionA1bNode = MAPPER.readTree(sessionA1b.getBody());
        assertThat(sessionA1bNode.get("deviceId").asText()).isEqualTo(deviceA1Id.toString());
        assertThat(sessionA1bNode.get("sessionId").asText()).isNotEqualTo(sessionA1Id.toString());

        Map<String, Object> deviceA2Body = new LinkedHashMap<>();
        deviceA2Body.put("deviceKey", deviceA2Key);
        deviceA2Body.put("name", "A2 Laptop");
        deviceA2Body.put("platform", "WINDOWS");
        ResponseEntity<String> createdA2 = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", loginA2.accessToken(),
                MAPPER.writeValueAsString(deviceA2Body));
        assertThat(createdA2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode deviceA2 = MAPPER.readTree(createdA2.getBody());
        deviceA2Id = UUID.fromString(deviceA2.get("deviceId").asText());

        ResponseEntity<String> noHeader = call(HttpMethod.GET, "/v1/workspaces/" + workspaceId,
                loginA1.accessToken());
        assertThat(noHeader.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(MAPPER.readTree(noHeader.getBody()).get("code").asText())
                .isEqualTo("device_not_active");
        assertThat(call(HttpMethod.GET, "/v1/workspaces/" + workspaceId, loginA1.accessToken(),
                UUID.randomUUID().toString()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        JsonNode workspaceView = MAPPER.readTree(call(HttpMethod.GET,
                "/v1/workspaces/" + workspaceId, loginA1.accessToken(), deviceA1Key).getBody());
        assertThat(workspaceView.get("id").asText()).isEqualTo(workspaceId.toString());

        JsonNode devices = MAPPER.readTree(call(HttpMethod.GET,
                "/v1/workspaces/" + workspaceId + "/devices", loginA1.accessToken(),
                deviceA1Key).getBody());
        assertThat(containsId(devices, deviceA1Id)).isTrue();
        assertThat(containsId(devices, deviceA2Id)).isTrue();

        JsonNode entitlements = MAPPER.readTree(call(HttpMethod.GET,
                "/v1/workspaces/" + workspaceId + "/entitlements", loginA1.accessToken(),
                deviceA1Key).getBody());
        Map<String, String> statuses = new LinkedHashMap<>();
        entitlements.forEach(node -> statuses.put(node.get("feature").asText(),
                node.get("status").asText()));
        assertThat(statuses).containsEntry("local_core", "ACTIVE")
                .containsEntry("cloud_sync", "NOT_CONNECTED").hasSize(4);

        String bClientId = "it-ws-b-" + UUID.randomUUID();
        Map<String, Object> bWorkspaceBody = new LinkedHashMap<>();
        bWorkspaceBody.put("clientWorkspaceId", bClientId);
        bWorkspaceBody.put("displayName", "B WS");
        bWorkspaceBody.put("schemaVersion", 1);
        ResponseEntity<String> bWorkspace = call(HttpMethod.POST, "/v1/workspaces",
                loginB.accessToken(), MAPPER.writeValueAsString(bWorkspaceBody));
        assertThat(bWorkspace.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        workspaceBId = UUID.fromString(MAPPER.readTree(bWorkspace.getBody()).get("id").asText());
        deviceBKey = UUID.randomUUID().toString();
        Map<String, Object> deviceBBody = new LinkedHashMap<>();
        deviceBBody.put("deviceKey", deviceBKey);
        deviceBBody.put("name", "B Device");
        deviceBBody.put("platform", "WINDOWS");
        ResponseEntity<String> createdB = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceBId + "/devices", loginB.accessToken(),
                MAPPER.writeValueAsString(deviceBBody));
        assertThat(createdB.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        deviceBId = UUID.fromString(MAPPER.readTree(createdB.getBody()).get("deviceId").asText());

        ResponseEntity<String> crossAccount = call(HttpMethod.GET,
                "/v1/workspaces/" + workspaceId, loginB.accessToken(), deviceBKey);
        assertThat(crossAccount.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(MAPPER.readTree(crossAccount.getBody()).get("code").asText())
                .isEqualTo("device_not_active");
        assertThat(call(HttpMethod.GET, "/v1/workspaces/" + workspaceId, loginB.accessToken(),
                deviceA1Key).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        JsonNode auditA = MAPPER.readTree(call(HttpMethod.GET,
                "/v1/accounts/me/audit?limit=100", loginA1.accessToken()).getBody());
        assertThat(hasAudit(auditA, "workspace.register", "SUCCESS")).isTrue();
        assertThat(hasAudit(auditA, "device.register", "SUCCESS")).isTrue();
    }

    @Test
    @Order(5)
    void revocationTerminatesKeycloakSessionsAndIsolatesOtherDevices() throws Exception {
        assertThat(refresh(loginA1).status()).isEqualTo(200);

        assertThat(call(HttpMethod.DELETE,
                "/v1/workspaces/" + workspaceId + "/devices/" + deviceA1Id,
                loginA1.accessToken()).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> revokedCall = call(HttpMethod.GET,
                "/v1/workspaces/" + workspaceId, loginA1.accessToken(), deviceA1Key);
        assertThat(revokedCall.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(MAPPER.readTree(revokedCall.getBody()).get("code").asText())
                .isEqualTo("device_not_active");

        assertThat(refresh(loginA1).status()).isEqualTo(400);
        assertThat(refresh(loginA1).error()).isEqualTo("invalid_grant");
        assertThat(refresh(loginA1b).status()).isEqualTo(400);
        assertThat(refresh(loginA1b).error()).isEqualTo("invalid_grant");

        assertThat(call(HttpMethod.GET, "/v1/workspaces/" + workspaceId,
                loginA2.accessToken(), deviceA2Key).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refresh(loginA2).status()).isEqualTo(200);

        assertThat(call(HttpMethod.DELETE,
                "/v1/workspaces/" + workspaceId + "/devices/" + deviceA1Id,
                loginA2.accessToken()).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        Integer deviceState = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM fa_device WHERE id = ? AND state = 'REVOKED'",
                Integer.class, deviceA1Id);
        assertThat(deviceState).isEqualTo(1);
        Integer activeSessions = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM fa_device_session WHERE device_id = ? AND state = 'ACTIVE'",
                Integer.class, deviceA1Id);
        assertThat(activeSessions).isZero();
        Integer revokedSessions = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM fa_device_session WHERE device_id = ? AND state = 'REVOKED'",
                Integer.class, deviceA1Id);
        assertThat(revokedSessions).isGreaterThanOrEqualTo(2);

        Map<String, Object> replayBody = new LinkedHashMap<>();
        replayBody.put("deviceKey", deviceA1Key);
        replayBody.put("name", "A1 Desktop");
        replayBody.put("platform", "WINDOWS");
        ResponseEntity<String> replay = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", loginA1b.accessToken(),
                MAPPER.writeValueAsString(replayBody));
        // Fail-closed: the revoked sid is tombstoned, so registration is rejected before
        // the device-level conflict shaper can run.
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(MAPPER.readTree(replay.getBody()).get("code").asText())
                .isEqualTo("device_not_active");

        Login freshLogin = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        ResponseEntity<String> reactivated = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", freshLogin.accessToken(),
                MAPPER.writeValueAsString(replayBody));
        assertThat(reactivated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(MAPPER.readTree(reactivated.getBody()).get("deviceReactivated").asBoolean())
                .isTrue();

        JsonNode auditA = MAPPER.readTree(call(HttpMethod.GET,
                "/v1/accounts/me/audit?limit=100", loginA2.accessToken()).getBody());
        assertThat(hasAudit(auditA, "device.revoke", "SUCCESS")).isTrue();
    }

    @Test
    @Order(6)
    void concurrentRevocationHasOneKeycloakSideEffect() throws Exception {
        Login login = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        String deviceKey = UUID.randomUUID().toString();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deviceKey", deviceKey);
        body.put("name", "Concurrent");
        body.put("platform", "WINDOWS");
        ResponseEntity<String> created = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", login.accessToken(),
                MAPPER.writeValueAsString(body));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID deviceId = UUID.fromString(MAPPER.readTree(created.getBody()).get("deviceId").asText());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<HttpStatus>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return HttpStatus.valueOf(call(HttpMethod.DELETE,
                            "/v1/workspaces/" + workspaceId + "/devices/" + deviceId,
                            login.accessToken()).getStatusCode().value());
                }));
            }
            start.countDown();
            for (Future<HttpStatus> future : futures) {
                assertThat(future.get()).isEqualTo(HttpStatus.NO_CONTENT);
            }
        } finally {
            pool.shutdownNow();
        }

        Integer nonIdempotent = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM fa_audit_event
                WHERE action = 'device.revoke' AND resource_id = ?
                  AND detail ->> 'idempotent' = 'false'
                """, Integer.class, deviceId.toString());
        assertThat(nonIdempotent).isEqualTo(1);
        Integer idempotent = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM fa_audit_event
                WHERE action = 'device.revoke' AND resource_id = ?
                  AND detail ->> 'idempotent' = 'true'
                """, Integer.class, deviceId.toString());
        assertThat(idempotent).isEqualTo(1);
        Integer active = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM fa_device_session WHERE device_id = ? AND state = 'ACTIVE'",
                Integer.class, deviceId);
        assertThat(active).isZero();
        assertThat(refresh(login).status()).isEqualTo(400);
        assertThat(call(HttpMethod.GET, "/v1/workspaces/" + workspaceId,
                login.accessToken(), deviceKey).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @Order(7)
    void expiredDeviceSessionIsRejectedWith403() throws Exception {
        Login login = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        String deviceKey = UUID.randomUUID().toString();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deviceKey", deviceKey);
        body.put("name", "Expired");
        body.put("platform", "WINDOWS");
        ResponseEntity<String> created = call(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", login.accessToken(),
                MAPPER.writeValueAsString(body));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID sessionId = UUID.fromString(MAPPER.readTree(created.getBody()).get("sessionId").asText());
        jdbcTemplate.update(
                "UPDATE fa_device_session SET expires_at = now() - interval '1 minute' WHERE id = ?",
                sessionId);

        ResponseEntity<String> expired = call(HttpMethod.GET, "/v1/workspaces/" + workspaceId,
                login.accessToken(), deviceKey);
        assertThat(expired.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(MAPPER.readTree(expired.getBody()).get("code").asText())
                .isEqualTo("device_not_active");
    }

    @Test
    @Order(8)
    void expiredRealAccessTokenIs401() throws Exception {
        String adminToken = masterAdminToken();
        assumeTrue(adminToken != null, "local Keycloak master admin unavailable; expiry IT skipped");
        String shortClientId = "fa-it-short-" + UUID.randomUUID().toString().substring(0, 8);
        String shortClientUuid = null;
        try {
            TokenResponse desktop = admin(HttpMethod.GET,
                    "/admin/realms/fitnessanalyzer/clients?clientId="
                            + URLEncoder.encode(clientId, StandardCharsets.UTF_8), adminToken, null);
            JsonNode desktopClient = MAPPER.readTree(desktop.body());
            if (desktopClient.isArray()) {
                desktopClient = desktopClient.get(0);
            }
            List<String> defaultScopes = new ArrayList<>();
            desktopClient.path("defaultClientScopes").forEach(node -> defaultScopes.add(node.asText()));
            Map<String, Object> representation = new LinkedHashMap<>();
            representation.put("clientId", shortClientId);
            representation.put("name", "FA IT short-lived token client");
            representation.put("enabled", true);
            representation.put("protocol", "openid-connect");
            representation.put("publicClient", true);
            representation.put("standardFlowEnabled", false);
            representation.put("implicitFlowEnabled", false);
            representation.put("directAccessGrantsEnabled", true);
            representation.put("defaultClientScopes", defaultScopes);
            representation.put("attributes", Map.of("access.token.lifespan", "1"));
            TokenResponse create = admin(HttpMethod.POST, "/admin/realms/fitnessanalyzer/clients",
                    adminToken, MAPPER.writeValueAsString(representation));
            assertThat(create.status()).isEqualTo(201);
            JsonNode found = MAPPER.readTree(admin(HttpMethod.GET,
                    "/admin/realms/fitnessanalyzer/clients?clientId="
                            + URLEncoder.encode(shortClientId, StandardCharsets.UTF_8),
                    adminToken, null).body());
            if (found.isArray()) {
                found = found.get(0);
            }
            shortClientUuid = found.path("id").asText();

            Login shortLogin = loginWithClient(shortClientId,
                    env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                    env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
            boolean audience = false;
            for (JsonNode node : claims(shortLogin.accessToken()).path("aud")) {
                if ("fitnessanalyzer-cloud-api".equals(node.asText())) {
                    audience = true;
                }
            }
            assumeTrue(audience, "short-lived client token lacks the cloud audience; expiry IT skipped");
            // The resource server allows 60s of clock skew (JwtValidators default), so a
            // real 1-second token only becomes unambiguously expired after that window.
            Thread.sleep(65_000);
            ResponseEntity<String> expired = call(HttpMethod.GET, "/v1/accounts/me",
                    shortLogin.accessToken());
            assertThat(expired.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(MAPPER.readTree(expired.getBody()).get("code").asText())
                    .isEqualTo("unauthenticated");
        } finally {
            if (shortClientUuid != null) {
                try {
                    admin(HttpMethod.DELETE,
                            "/admin/realms/fitnessanalyzer/clients/"
                                    + URLEncoder.encode(shortClientUuid, StandardCharsets.UTF_8),
                            adminToken, null);
                } catch (RuntimeException ignored) {
                    log.warn("Unable to delete short-lived IT client {}", shortClientId);
                }
            }
        }
    }
    // ---------------------------------------------------------------- helpers

    private ResponseEntity<String> call(HttpMethod method, String path, String token) {
        return exchange(method, path, token, null, null);
    }

    /**
     * Four-argument form: POST/PATCH pass a JSON body; GET/DELETE pass a device key.
     * The test only uses device headers on reads/deletes, so the method selects the meaning.
     */
    private ResponseEntity<String> call(HttpMethod method, String path, String token,
            String fourth) {
        if (method == HttpMethod.POST || method == HttpMethod.PATCH) {
            return exchange(method, path, token, null, fourth);
        }
        return exchange(method, path, token, fourth, null);
    }

    private ResponseEntity<String> exchange(HttpMethod method, String path, String token,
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

    private static boolean containsId(JsonNode array, UUID id) {
        if (array == null) {
            return false;
        }
        JsonNode items = array.isArray() ? array : array.path("items");
        if (!items.isArray()) {
            return false;
        }
        for (JsonNode node : items) {
            if (id.toString().equals(node.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAudit(JsonNode page, String action, String outcome) {
        JsonNode items = page.path("items");
        if (!items.isArray()) {
            return false;
        }
        for (JsonNode item : items) {
            if (action.equals(item.path("action").asText())
                    && outcome.equals(item.path("outcome").asText())) {
                return true;
            }
        }
        return false;
    }

    private static TokenResponse refresh(Login login) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("client_id", clientId);
        form.put("refresh_token", login.refreshToken());
        return tokenRequest(issuer + "/protocol/openid-connect/token", form);
    }

    private static Login login(String username, String password) {
        return loginWithClient(clientId, username, password);
    }

    private static Login loginWithClient(String client, String username, String password) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "password");
        form.put("client_id", client);
        form.put("username", username);
        form.put("password", password);
        form.put("scope", "openid profile email");
        TokenResponse response = tokenRequest(issuer + "/protocol/openid-connect/token", form);
        if (response.status() != 200) {
            throw new IllegalStateException("token endpoint returned " + response.status()
                    + " for " + username + " (check FA_CLOUD_IT prerequisites): " + response.body());
        }
        try {
            JsonNode node = MAPPER.readTree(response.body());
            String accessToken = node.path("access_token").asText();
            String refreshToken = node.path("refresh_token").asText();
            String sid = claims(accessToken).path("sid").asText();
            return new Login(accessToken, refreshToken, sid);
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to parse token response", ex);
        }
    }

    private static JsonNode claims(String jwt) {
        try {
            int first = jwt.indexOf('.');
            int second = jwt.indexOf('.', first + 1);
            byte[] decoded = Base64.getUrlDecoder().decode(jwt.substring(first + 1, second));
            return MAPPER.readTree(decoded);
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to decode JWT claims", ex);
        }
    }

    private static TokenResponse tokenRequest(String url, Map<String, String> form) {
        try {
            StringBuilder body = new StringBuilder();
            form.forEach((key, value) -> {
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append(URLEncoder.encode(key, StandardCharsets.UTF_8)).append('=')
                        .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            });
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(),
                            StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new TokenResponse(response.statusCode(), response.body());
        } catch (Exception ex) {
            throw new IllegalStateException("token request failed: " + url, ex);
        }
    }

    private static String masterAdminToken() {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "password");
        form.put("client_id", "admin-cli");
        form.put("username", env("FA_TEST_ADMIN_USER", "admin"));
        form.put("password", env("FA_TEST_ADMIN_PASSWORD", "adm_local_2026"));
        try {
            TokenResponse response = tokenRequest(
                    adminBase + "/realms/master/protocol/openid-connect/token", form);
            if (response.status() != 200) {
                return null;
            }
            return MAPPER.readTree(response.body()).path("access_token").asText();
        } catch (Exception ex) {
            return null;
        }
    }

    private static TokenResponse admin(HttpMethod method, String path, String token,
            String body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(adminBase + path))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json");
            if (body == null) {
                builder.method(method.name(), HttpRequest.BodyPublishers.noBody());
            } else {
                builder.header("Content-Type", "application/json")
                        .method(method.name(),
                                HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            }
            HttpResponse<String> response = HTTP.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new TokenResponse(response.statusCode(), response.body());
        } catch (Exception ex) {
            throw new IllegalStateException("admin request failed: " + path, ex);
        }
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private record Login(String accessToken, String refreshToken, String sid) {
    }

    private record TokenResponse(int status, String body) {
        String error() {
            try {
                return MAPPER.readTree(body).path("error").asText();
            } catch (Exception ex) {
                return "";
            }
        }
    }
}
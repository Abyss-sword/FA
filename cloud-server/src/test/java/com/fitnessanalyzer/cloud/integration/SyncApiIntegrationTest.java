package com.fitnessanalyzer.cloud.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.config.JwtValidationSupport;
import com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository;
import com.fitnessanalyzer.cloud.sync.SyncProperties;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * 3.5-B Lite 同步真实 HTTP + PostgreSQL 集成测试（测试自签名 JWT，不需要 Keycloak）。
 *
 * <p>走真实 SecurityFilterChain、DeviceSessionInterceptor、workspace OWNER 授权和 V6
 * 数据库，覆盖：push/pull/ack 端到端、receipt 幂等与 409、设备撤销后 403
 * {@code device_not_active}、跨账号 403、非 OWNER 成员 403、开关关闭 403
 * {@code sync_not_enabled}、请求体上限 413。数据库不可用时整类跳过。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "fa.sync.enabled=true",
        "fa.backup.cleanup-enabled=false",
        "fa.keycloak-admin.base-url=http://127.0.0.1:1",
        "fa.cloud.issuer-uri=" + SyncApiIntegrationTest.ISSUER,
        "fa.cloud.audience=" + SyncApiIntegrationTest.AUDIENCE,
        "fa.cloud.jwk-set-uri=http://127.0.0.1:1/jwks"})
@Import(SyncApiIntegrationTest.JwtTestConfig.class)
@EnabledIf("databaseAvailable")
class SyncApiIntegrationTest {

    static final String ISSUER = "http://127.0.0.1:55999/realms/sync-it";
    static final String AUDIENCE = "fitnessanalyzer-cloud-api";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final KeyPair KEY_PAIR;
    private static final JwtEncoder ENCODER;

    static {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KEY_PAIR = generator.generateKeyPair();
            RSAKey rsaKey = new RSAKey.Builder((RSAPublicKey) KEY_PAIR.getPublic())
                    .privateKey((RSAPrivateKey) KEY_PAIR.getPrivate())
                    .keyID("sync-it")
                    .algorithm(com.nimbusds.jose.JWSAlgorithm.RS256)
                    .build();
            JWKSource<SecurityContext> source = new ImmutableJWKSet<>(new JWKSet(rsaKey));
            ENCODER = new NimbusJwtEncoder(source);
        } catch (Exception failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SyncProperties syncProperties;

    @Autowired
    private IdpSessionGuardRepository guards;

    static boolean databaseAvailable() {
        String url = env("FA_CLOUD_DB_URL", "jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer");
        String user = env("FA_CLOUD_DB_USER", "fa");
        String password = env("FA_CLOUD_DB_PASSWORD", "fa_dev_password");
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            return connection.isValid(2);
        } catch (SQLException unavailable) {
            return false;
        }
    }

    @Test
    void syncApiEndToEndWithRealHttpSecurityAndDatabase() throws Exception {
        String suffix = UUID.randomUUID().toString();
        Login loginA = new Login(token("subject-a-" + suffix, "sid-a1-" + suffix), "A");
        Login loginB = new Login(token("subject-b-" + suffix, "sid-b1-" + suffix), "B");

        UUID workspaceA = createWorkspace(loginA, "it-sync-a-" + suffix);
        String deviceKeyA = UUID.randomUUID().toString();
        JsonNode deviceA = createDevice(loginA, workspaceA, deviceKeyA);
        UUID deviceIdA = UUID.fromString(deviceA.get("deviceId").asText());

        String sessionId = UUID.randomUUID().toString();
        String workoutId = UUID.randomUUID().toString();
        String sessionPayload = "base64(session-" + suffix + ")";
        String schedulePayload = "base64(schedule-" + suffix + ")";
        String receiptId = UUID.randomUUID().toString();
        String pushBody = pushBody(receiptId, deviceKeyA,
                record("SESSION", sessionId, 1, sessionPayload),
                record("SCHEDULE", workoutId, 3, schedulePayload));

        ResponseEntity<JsonNode> pushed = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/sync/push", loginA, deviceKeyA, pushBody);
        assertThat(pushed.getStatusCode().value()).as(pushed.getBody().toString()).isEqualTo(200);
        JsonNode pushResponse = pushed.getBody();
        assertThat(pushResponse.get("accepted").asInt()).isEqualTo(2);
        assertThat(pushResponse.get("duplicates").asInt()).isZero();
        assertThat(pushResponse.get("conflicts").asInt()).isZero();
        assertThat(pushResponse.get("records")).hasSize(2);
        assertThat(pushResponse.get("records").get(0).get("outcome").asText())
                .isEqualTo("STORED");
        assertThat(pushResponse.get("records").get(0).get("sha256").asText())
                .isEqualTo(sha256(sessionPayload));
        long maxSeq = pushResponse.get("serverMaxSeq").asLong();
        assertThat(maxSeq).isPositive();

        // 同 receipt + 同请求：原响应回放。
        ResponseEntity<JsonNode> replayed = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/sync/push", loginA, deviceKeyA, pushBody);
        assertThat(replayed.getStatusCode().value()).isEqualTo(200);
        assertThat(replayed.getBody()).isEqualTo(pushResponse);

        // changes：server_seq 升序，originDeviceId = X-Device-Key。
        ResponseEntity<JsonNode> changes = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/sync/changes?afterSeq=0&limit=10",
                loginA, deviceKeyA, null);
        assertThat(changes.getStatusCode().value()).isEqualTo(200);
        JsonNode changesBody = changes.getBody();
        assertThat(changesBody.get("records")).hasSize(2);
        assertThat(changesBody.get("records").get(0).get("originDeviceId").asText())
                .isEqualTo(deviceKeyA);
        assertThat(changesBody.get("records").get(0).get("serverSeq").asLong())
                .isLessThan(changesBody.get("records").get(1).get("serverSeq").asLong());
        assertThat(changesBody.get("serverMaxSeq").asLong()).isEqualTo(maxSeq);
        long nextSeq = changesBody.get("nextSeq").asLong();
        assertThat(nextSeq).isEqualTo(maxSeq);

        // state 初始 0；ack 后单调推进。
        JsonNode initialState = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/sync/state", loginA, deviceKeyA, null)
                .getBody();
        assertThat(initialState.get("deviceId").asText()).isEqualTo(deviceKeyA);
        assertThat(initialState.get("lastAckSeq").asLong()).isZero();
        assertThat(initialState.get("lastSyncAt").isNull()).isTrue();
        assertThat(initialState.get("serverMaxSeq").asLong()).isEqualTo(maxSeq);

        ResponseEntity<JsonNode> acked = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/sync/ack", loginA, deviceKeyA,
                "{\"cursor\":" + nextSeq + "}");
        assertThat(acked.getStatusCode().value()).isEqualTo(200);
        assertThat(acked.getBody().get("acknowledgedCursor").asLong()).isEqualTo(nextSeq);
        assertThat(acked.getBody().get("lastSyncAt").isNull()).isFalse();

        JsonNode afterAck = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/sync/state", loginA, deviceKeyA, null)
                .getBody();
        assertThat(afterAck.get("lastAckSeq").asLong()).isEqualTo(nextSeq);

        ResponseEntity<JsonNode> beyondMax = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/sync/ack", loginA, deviceKeyA,
                "{\"cursor\":" + (maxSeq + 1) + "}");
        assertThat(beyondMax.getStatusCode().value()).isEqualTo(400);
        assertThat(beyondMax.getBody().get("code").asText()).isEqualTo("invalid_cursor");

        // 同一 receipt 不同请求 → 409 receipt_mismatch。
        String mismatchedBody = pushBody(receiptId, deviceKeyA,
                record("SESSION", sessionId, 1, "base64(changed-" + suffix + ")"));
        ResponseEntity<JsonNode> mismatch = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/sync/push", loginA, deviceKeyA, mismatchedBody);
        assertThat(mismatch.getStatusCode().value()).isEqualTo(409);
        assertThat(mismatch.getBody().get("code").asText()).isEqualTo("receipt_mismatch");

        // 非 OWNER 成员：可注册设备（requireMember），但 sync 必须 403 forbidden。
        UUID workspaceB = createWorkspace(loginB, "it-sync-b-" + suffix);
        String deviceKeyB = UUID.randomUUID().toString();
        createDevice(loginB, workspaceB, deviceKeyB);
        ResponseEntity<JsonNode> stranger = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/sync/state", loginB, deviceKeyB, null);
        assertThat(stranger.getStatusCode().value()).isEqualTo(403);
        assertThat(stranger.getBody().get("code").asText()).isEqualTo("device_not_active");

        UUID accountBId = UUID.fromString(json(HttpMethod.GET, "/v1/accounts/me", loginB,
                null, null).getBody().get("id").asText());
        jdbc.sql("""
                        INSERT INTO fa_workspace_membership (id, workspace_id, account_id, role, state)
                        VALUES (:id, :workspaceId, :accountId, 'MEMBER', 'ACTIVE')
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", workspaceA)
                .param("accountId", accountBId)
                .update();
        Login loginB2 = new Login(token("subject-b-" + suffix, "sid-b2-" + suffix), "B2");
        String deviceKeyB2 = UUID.randomUUID().toString();
        createDevice(loginB2, workspaceA, deviceKeyB2);
        ResponseEntity<JsonNode> nonOwner = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/sync/push", loginB2, deviceKeyB2,
                pushBody(UUID.randomUUID().toString(), deviceKeyB2,
                        record("SESSION", UUID.randomUUID().toString(), 1,
                                "base64(non-owner)")));
        assertThat(nonOwner.getStatusCode().value()).isEqualTo(403);
        assertThat(nonOwner.getBody().get("code").asText()).isEqualTo("forbidden");

        // 开关关闭：所有 sync 端点 403 sync_not_enabled（在撤销设备前验证）。
        syncProperties.setEnabled(false);
        try {
            ResponseEntity<JsonNode> disabled = json(HttpMethod.GET,
                    "/v1/workspaces/" + workspaceA + "/sync/state", loginA, deviceKeyA, null);
            assertThat(disabled.getStatusCode().value()).isEqualTo(403);
            assertThat(disabled.getBody().get("code").asText()).isEqualTo("sync_not_enabled");
        } finally {
            syncProperties.setEnabled(true);
        }

        // 请求体 > 1 MiB：过滤器 413 payload_too_large。
        String oversized = "{\"x\":\"" + "a".repeat(1_048_600) + "\"}";
        ResponseEntity<JsonNode> tooLarge = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/sync/push", loginA, deviceKeyA, oversized);
        assertThat(tooLarge.getStatusCode().value()).isEqualTo(413);
        assertThat(tooLarge.getBody().get("code").asText()).isEqualTo("payload_too_large");

        // 设备撤销（本地 revocation outbox 转换）后旧 X-Device-Key → 403 device_not_active。
        guards.enqueueDevice(deviceIdA);
        ResponseEntity<JsonNode> revoked = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/sync/state", loginA, deviceKeyA, null);
        assertThat(revoked.getStatusCode().value()).isEqualTo(403);
        assertThat(revoked.getBody().get("code").asText()).isEqualTo("device_not_active");
    }

    @Test
    void rateLimitReturns429AfterThePerDeviceBudgetIsExhausted() throws Exception {
        String suffix = UUID.randomUUID().toString();
        Login login = new Login(token("subject-rate-" + suffix, "sid-rate-" + suffix), "RATE");
        UUID workspace = createWorkspace(login, "it-sync-rate-" + suffix);
        String deviceKey = UUID.randomUUID().toString();
        createDevice(login, workspace, deviceKey);

        syncProperties.setRateLimitPerMinute(2);
        try {
            assertThat(json(HttpMethod.GET, "/v1/workspaces/" + workspace + "/sync/state",
                    login, deviceKey, null).getStatusCode().value()).isEqualTo(200);
            assertThat(json(HttpMethod.GET, "/v1/workspaces/" + workspace + "/sync/state",
                    login, deviceKey, null).getStatusCode().value()).isEqualTo(200);
            ResponseEntity<JsonNode> limited = json(HttpMethod.GET,
                    "/v1/workspaces/" + workspace + "/sync/state", login, deviceKey, null);
            assertThat(limited.getStatusCode().value()).isEqualTo(429);
            assertThat(limited.getBody().get("code").asText()).isEqualTo("rate_limited");
        } finally {
            syncProperties.setRateLimitPerMinute(60);
        }
    }

    // ------------------------------------------------------------------ HTTP

    private UUID createWorkspace(Login login, String clientWorkspaceId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientWorkspaceId", clientWorkspaceId);
        body.put("displayName", "Sync IT Workspace");
        body.put("schemaVersion", 1);
        ResponseEntity<JsonNode> response = json(HttpMethod.POST, "/v1/workspaces", login, null,
                MAPPER.writeValueAsString(body));
        assertThat(response.getStatusCode().value()).as(response.getBody().toString())
                .isEqualTo(201);
        return UUID.fromString(response.getBody().get("id").asText());
    }

    private JsonNode createDevice(Login login, UUID workspaceId, String deviceKey)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deviceKey", deviceKey);
        body.put("name", "Sync IT Device");
        body.put("platform", "WINDOWS");
        ResponseEntity<JsonNode> response = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", login, null,
                MAPPER.writeValueAsString(body));
        assertThat(response.getStatusCode().value()).as(response.getBody().toString())
                .isEqualTo(201);
        return response.getBody();
    }

    private ResponseEntity<JsonNode> json(HttpMethod method, String path, Login login,
            String deviceKey, String body) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.setBearerAuth(login.token());
        if (deviceKey != null) {
            headers.set("X-Device-Key", deviceKey);
        }
        HttpEntity<String> entity;
        if (body == null) {
            entity = new HttpEntity<>(headers);
        } else {
            headers.setContentType(MediaType.APPLICATION_JSON);
            entity = new HttpEntity<>(body, headers);
        }
        ResponseEntity<String> response = rest.exchange("http://127.0.0.1:" + port + path, method,
                entity, String.class);
        JsonNode node = response.getBody() == null || response.getBody().isBlank()
                ? MAPPER.createObjectNode() : MAPPER.readTree(response.getBody());
        return new ResponseEntity<>(node, response.getHeaders(), response.getStatusCode());
    }

    // ------------------------------------------------------------------ data

    private static String pushBody(String receiptId, String deviceId, JsonNode... records)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("receiptId", receiptId);
        body.put("deviceId", deviceId);
        body.put("records", List.of(records));
        return MAPPER.writeValueAsString(body);
    }

    private static JsonNode record(String entityType, String entityId, int revision,
            String payload) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("entityType", entityType);
        record.put("entityId", entityId);
        record.put("revision", revision);
        record.put("deleted", false);
        record.put("clientCreatedAt", "2026-12-07T08:00:00Z");
        record.put("payload", payload);
        return MAPPER.valueToTree(record);
    }

    private static String token(String subject, String sid) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(subject)
                .audience(List.of(AUDIENCE))
                .claim("sid", sid)
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId("sync-it").build();
        return ENCODER.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private record Login(String token, String label) {
    }

    @TestConfiguration
    static class JwtTestConfig {

        @Bean
        @Primary
        JwtDecoder testJwtDecoder() {
            NimbusJwtDecoder decoder =
                    NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEY_PAIR.getPublic()).build();
            decoder.setJwtValidator(JwtValidationSupport.validators(ISSUER, AUDIENCE));
            return decoder;
        }
    }
}

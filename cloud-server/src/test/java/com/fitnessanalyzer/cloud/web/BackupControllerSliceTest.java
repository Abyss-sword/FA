package com.fitnessanalyzer.cloud.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.config.DeviceSessionWebConfig;
import com.fitnessanalyzer.cloud.config.JwtValidationSupport;
import com.fitnessanalyzer.cloud.config.SecurityConfig;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.BackupObject;
import com.fitnessanalyzer.cloud.domain.DeviceSession;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.BackupKeyService;
import com.fitnessanalyzer.cloud.service.BackupService;
import com.fitnessanalyzer.cloud.service.BackupService.BackupChunkContent;
import com.fitnessanalyzer.cloud.service.BackupService.CreateUploadOutcome;
import com.fitnessanalyzer.cloud.service.BackupService.DownloadContent;
import com.fitnessanalyzer.cloud.service.BackupSettingsService;
import com.fitnessanalyzer.cloud.service.DeviceSessionService;
import com.fitnessanalyzer.cloud.service.WorkspaceService;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupDetail;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupListResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupSummary;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.ChunkUploadResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitQuota;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.KeyEnvelopeResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.PolicyResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.QuotaResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.UploadProgressResponse;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.io.ByteArrayInputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 备份 REST 契约切片测试：真实安全过滤器链 + 真实 JWT 校验，服务层 mock。
 * 覆盖状态码、JSON 字段、二进制下载头、请求体上限和错误码映射。
 */
@WebMvcTest(controllers = {BackupController.class, BackupKeyController.class,
        BackupSettingsController.class})
@Import({SecurityConfig.class, DeviceSessionWebConfig.class,
        BackupControllerSliceTest.JwtTestConfig.class})
class BackupControllerSliceTest {

    private static final String ISSUER = "http://127.0.0.1:8180/realms/fitnessanalyzer";
    private static final String AUDIENCE = "fitnessanalyzer-cloud-api";
    private static final String SUBJECT = "subject-backup";
    private static final UUID ACCOUNT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID WORKSPACE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID DEVICE_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SESSION_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID UPLOAD_ID = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final UUID BACKUP_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final UUID ENVELOPE_ID = UUID.fromString("88888888-8888-8888-8888-888888888888");
    private static final String DEVICE_KEY = "6f1f7c2a-0f5c-4d8d-9c31-2c3e1a4b5d6e";
    private static final String SHA = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    private static final Account ACCOUNT = new Account(ACCOUNT_ID, "a@example.test", "Account A",
            "ACTIVE", "zh-CN", "Asia/Shanghai", NOW, NOW);
    private static final DeviceSession DEVICE_SESSION = new DeviceSession(SESSION_ID, DEVICE_ID,
            ACCOUNT_ID, WORKSPACE_ID, ISSUER, "sid-backup", SUBJECT, "ACTIVE", NOW, NOW,
            NOW.plusSeconds(3600), null, null);

    private static KeyPair keyPair;
    private static JwtEncoder encoder;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private AccountService accountService;
    @MockitoBean
    private WorkspaceService workspaceService;
    @MockitoBean
    private DeviceSessionService deviceSessionService;
    @MockitoBean
    private com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository guards;
    @MockitoBean
    private BackupService backupService;
    @MockitoBean
    private BackupKeyService backupKeyService;
    @MockitoBean
    private BackupSettingsService backupSettingsService;

    static {
        try {
            generateKeys();
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        RSAKey rsaKey = new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                .privateKey((RSAPrivateKey) keyPair.getPrivate())
                .keyID("slice-test")
                .algorithm(com.nimbusds.jose.JWSAlgorithm.RS256)
                .build();
        JWKSource<SecurityContext> source = new ImmutableJWKSet<>(new JWKSet(rsaKey));
        encoder = new NimbusJwtEncoder(source);
    }

    @BeforeEach
    void stubAuthentication() {
        lenient().when(accountService.authenticate(any(Jwt.class))).thenReturn(ACCOUNT);
        lenient().when(deviceSessionService.enforce(any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    String deviceKey = invocation.getArgument(2);
                    if (deviceKey == null || deviceKey.isBlank()) {
                        throw ApiException.deviceNotActive();
                    }
                    return DEVICE_SESSION;
                });
    }

    @Test
    void createUploadReturns201WithProgressContract() throws Exception {
        when(backupService.createUpload(any(), eq(WORKSPACE_ID), eq(DEVICE_ID), any()))
                .thenReturn(new CreateUploadOutcome(progress("OPEN", List.of(), 0L), true));

        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/backups/uploads")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUploadBody()))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.uploadId").value(UPLOAD_ID.toString()))
                .andExpect(jsonPath("$.backupId").value(BACKUP_ID.toString()))
                .andExpect(jsonPath("$.state").value("OPEN"))
                .andExpect(jsonPath("$.chunkSize").value(65536))
                .andExpect(jsonPath("$.expectedChunks").value(3))
                .andExpect(jsonPath("$.receivedChunks").isArray())
                .andExpect(jsonPath("$.bytesReceived").value(0));
    }

    @Test
    void createUploadIdempotentReturns200() throws Exception {
        when(backupService.createUpload(any(), eq(WORKSPACE_ID), any(), any()))
                .thenReturn(new CreateUploadOutcome(progress("OPEN", List.of(0, 1), 2040L), false));

        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/backups/uploads")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUploadBody()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bytesReceived").value(2040))
                .andExpect(jsonPath("$.receivedChunks[0]").value(0));
    }

    @Test
    void entitlementGateReturns403EntitlementRequired() throws Exception {
        when(backupService.createUpload(any(), eq(WORKSPACE_ID), any(), any()))
                .thenThrow(new ApiException(HttpStatus.FORBIDDEN, "entitlement_required",
                        "Cloud backup is not enabled for this workspace"));

        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/backups/uploads")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createUploadBody()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("entitlement_required"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void missingDeviceKeyReturns403DeviceNotActive() throws Exception {
        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backups")
                        .header("Authorization", bearer(validToken())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("device_not_active"));
    }

    @Test
    void invalidManifestPayloadReturns400ValidationError() throws Exception {
        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/backups/uploads")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_error"));
    }

    @Test
    void oversizedJsonRequestIsRejectedByFilter() throws Exception {
        String body = "{\"x\":\"" + "a".repeat(270_000) + "\"}";
        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/backups/uploads")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
    }

    @Test
    void chunkUploadAcceptsOctetStreamAndReturnsProgress() throws Exception {
        when(backupService.uploadChunk(any(), eq(WORKSPACE_ID), eq(UPLOAD_ID), eq(0), eq(SHA),
                any(), anyLong())).thenReturn(new ChunkUploadResponse(UPLOAD_ID, BACKUP_ID, 0, SHA,
                1016, 1016L, List.of(0), 2L));

        mockMvc.perform(put("/v1/workspaces/" + WORKSPACE_ID + "/backups/uploads/" + UPLOAD_ID
                        + "/chunks/0")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .header("X-Chunk-SHA256", SHA)
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(new byte[1016]))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chunkIndex").value(0))
                .andExpect(jsonPath("$.sha256").value(SHA))
                .andExpect(jsonPath("$.ciphertextBytes").value(1016))
                .andExpect(jsonPath("$.bytesReceived").value(1016));
    }

    @Test
    void commitReturnsBackupAndQuota() throws Exception {
        CommitResponse response = new CommitResponse(detail(), new CommitQuota(132_072, 10_737_418_240L, 1));
        when(backupService.commit(any(), eq(WORKSPACE_ID), eq(UPLOAD_ID), any()))
                .thenReturn(response);

        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/backups/uploads/" + UPLOAD_ID
                        + "/commit")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chunkHashes\":[\"" + SHA + "\"],\"contentSha256\":\""
                                + SHA + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backup.backupId").value(BACKUP_ID.toString()))
                .andExpect(jsonPath("$.backup.state").value("COMMITTED"))
                .andExpect(jsonPath("$.quota.usedBytes").value(132_072))
                .andExpect(jsonPath("$.quota.backupCount").value(1));
    }

    @Test
    void crossWorkspaceBackupIs404BackupNotFound() throws Exception {
        when(backupService.get(any(), eq(WORKSPACE_ID), eq(BACKUP_ID)))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "backup_not_found",
                        "Backup not found"));

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backups/" + BACKUP_ID)
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("backup_not_found"));
    }

    @Test
    void chunkDownloadReturnsRawBytesAndNoStoreHeaders() throws Exception {
        byte[] bytes = "cipher".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        BackupObject object = new BackupObject(UUID.randomUUID(), BACKUP_ID, 0,
                WORKSPACE_ID + "/" + BACKUP_ID + "/chunk-000000.bin", SHA, bytes.length, NOW);
        when(backupService.openChunk(any(), eq(WORKSPACE_ID), eq(BACKUP_ID), eq(0)))
                .thenReturn(new BackupChunkContent(object, new ByteArrayInputStream(bytes)));

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backups/" + BACKUP_ID
                        + "/chunks/0")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(content().bytes(bytes))
                .andExpect(header().string("X-Chunk-SHA256", SHA))
                .andExpect(header().string("Content-Length", String.valueOf(bytes.length)))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
    }

    @Test
    void fullDownloadStreamsConcatenatedChunks() throws Exception {
        byte[] bytes = "abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        BackupObject object = new BackupObject(UUID.randomUUID(), BACKUP_ID, 0,
                WORKSPACE_ID + "/" + BACKUP_ID + "/chunk-000000.bin", SHA, bytes.length, NOW);
        DownloadContent content = new DownloadContent(WORKSPACE_ID, BACKUP_ID, List.of(object),
                bytes.length);
        when(backupService.openDownload(any(), eq(WORKSPACE_ID), eq(BACKUP_ID)))
                .thenReturn(content);
        doAnswer(invocation -> {
            ((java.io.OutputStream) invocation.getArgument(1)).write(bytes);
            return null;
        }).when(backupService).writeDownload(eq(content), any());

        MvcResult result = mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backups/"
                        + BACKUP_ID + "/download")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(content().bytes(bytes));
    }

    @Test
    void deleteBackupReturns204() throws Exception {
        mockMvc.perform(delete("/v1/workspaces/" + WORKSPACE_ID + "/backups/" + BACKUP_ID)
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isNoContent());
        verify(backupService).delete(any(), eq(WORKSPACE_ID), eq(BACKUP_ID));
    }

    @Test
    void listReturnsItemsAndNextCursor() throws Exception {
        when(backupService.list(any(), eq(WORKSPACE_ID), isNull(), isNull()))
                .thenReturn(new BackupListResponse(List.of(summary()), null));

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backups")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].backupId").value(BACKUP_ID.toString()))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
    }

    @Test
    void keyListCreateAndRevoke() throws Exception {
        KeyEnvelopeResponse envelope = new KeyEnvelopeResponse(ENVELOPE_ID, "RECOVERY", 1, "PBKDF2-HMAC-SHA256",
                600_000, "c2FsdA==", "AES-256-GCM", "Y2lwaGVy", "bm9uY2U=", null, "laptop", NOW, null);
        when(backupKeyService.list(any(), eq(WORKSPACE_ID))).thenReturn(List.of(envelope));
        when(backupKeyService.create(any(), eq(WORKSPACE_ID), any())).thenReturn(envelope);

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backup-keys")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].envelopeId").value(ENVELOPE_ID.toString()))
                .andExpect(jsonPath("$.items[0].keyVersion").value(1));

        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/backup-keys")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"envelopeType":"RECOVERY","keyVersion":1,"kdf":"PBKDF2-HMAC-SHA256",
                                 "kdfIterations":600000,"kdfSalt":"c2FsdA==","cipher":"AES-256-GCM",
                                 "ciphertext":"Y2lwaGVy","nonce":"bm9uY2U="}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"));

        mockMvc.perform(delete("/v1/workspaces/" + WORKSPACE_ID + "/backup-keys/" + ENVELOPE_ID)
                        .param("force", "true")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isNoContent());
        verify(backupKeyService).revoke(any(), eq(WORKSPACE_ID), eq(ENVELOPE_ID), eq(true));
    }

    @Test
    void envelopeInUseReturns409() throws Exception {
        org.mockito.Mockito.doThrow(new ApiException(HttpStatus.CONFLICT, "envelope_in_use",
                        "Committing backups still depend on this key version"))
                .when(backupKeyService).revoke(any(), eq(WORKSPACE_ID), eq(ENVELOPE_ID), eq(false));

        mockMvc.perform(delete("/v1/workspaces/" + WORKSPACE_ID + "/backup-keys/" + ENVELOPE_ID)
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("envelope_in_use"));
    }

    @Test
    void quotaAndPolicyEndpoints() throws Exception {
        when(backupSettingsService.quota(any(), eq(WORKSPACE_ID)))
                .thenReturn(new QuotaResponse(132_072, 10_737_418_240L, 10_737_286_168L, 1, 10,
                        1_073_741_824L, 90));
        when(backupSettingsService.policy(any(), eq(WORKSPACE_ID)))
                .thenReturn(new PolicyResponse(10, 1_073_741_824L, 90));
        when(backupSettingsService.updatePolicy(any(), eq(WORKSPACE_ID), any()))
                .thenReturn(new PolicyResponse(5, 2_147_483_648L, 30));

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backup-quota")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.remainingBytes").value(10_737_286_168L))
                .andExpect(jsonPath("$.maxVersions").value(10));

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID + "/backups/policy")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keepDays").value(90));

        mockMvc.perform(put("/v1/workspaces/" + WORKSPACE_ID + "/backups/policy")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxVersions\":5,\"keepDays\":30,\"maxBytes\":2147483648}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxVersions").value(5));
    }

    @Test
    void malformedWorkspaceIdIs400() throws Exception {
        mockMvc.perform(get("/v1/workspaces/not-a-uuid/backups")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
    }

    private static UploadProgressResponse progress(String state, List<Integer> received,
            long bytesReceived) {
        return new UploadProgressResponse(UPLOAD_ID, BACKUP_ID, state, 65_536, 3, received,
                bytesReceived, NOW.plusSeconds(86_400), 1L);
    }

    private static BackupSummary summary() {
        return new BackupSummary(BACKUP_ID, "COMMITTED", NOW, NOW, 1,
                Map.of("training", true), 1, 3, 130_000L, 132_072L, "Desktop", NOW.plusSeconds(7_776_000));
    }

    private static BackupDetail detail() {
        return new BackupDetail(BACKUP_ID, "COMMITTED", NOW, NOW, 1, Map.of("training", true), 1, 3,
                130_000L, 132_072L, SHA, "FABK-1", "AES-256-GCM-CHUNKED-1", 65_536, "Desktop",
                NOW.plusSeconds(7_776_000), new ObjectMapper().createObjectNode());
    }

    private static String createUploadBody() {
        return """
                {"clientBackupId":"%s","manifest":{"containerFormat":"FABK-1",
                 "cipherSuite":"AES-256-GCM-CHUNKED-1","schemaVersion":1,"keyVersion":1,
                 "chunkSize":65536,"chunkCount":3,"plaintextBytes":130000,"ciphertextBytes":132072,
                 "contentSha256":"%s","scope":{"training":true},
                 "createdAt":"2026-12-07T00:00:00Z","deviceLabel":"Desktop"}}
                """.formatted(UUID.randomUUID(), SHA);
    }

    private static String validToken() {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER).subject(SUBJECT).audience(List.of(AUDIENCE))
                .claim("sid", "sid-backup")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId("slice-test").build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    @TestConfiguration
    static class JwtTestConfig {
        @Bean
        JwtDecoder jwtDecoder() {
            NimbusJwtDecoder decoder =
                    NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic()).build();
            decoder.setJwtValidator(JwtValidationSupport.validators(ISSUER, AUDIENCE));
            return decoder;
        }
    }
}
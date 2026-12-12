package com.fitnessanalyzer.cloud.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.config.DeviceSessionWebConfig;
import com.fitnessanalyzer.cloud.config.JwtValidationSupport;
import com.fitnessanalyzer.cloud.config.SecurityConfig;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Device;
import com.fitnessanalyzer.cloud.domain.DeviceSession;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.AuditQueryService;
import com.fitnessanalyzer.cloud.service.DeviceService;
import com.fitnessanalyzer.cloud.service.DeviceSessionService;
import com.fitnessanalyzer.cloud.service.EntitlementService;
import com.fitnessanalyzer.cloud.service.RegisterResult;
import com.fitnessanalyzer.cloud.service.WorkspaceService;
import com.fitnessanalyzer.cloud.web.dto.AccountDtos.UpdateAccountRequest;
import com.fitnessanalyzer.cloud.web.dto.PagedResponse;
import com.fitnessanalyzer.cloud.web.dto.WorkspaceDtos.RegisterWorkspaceRequest;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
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
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.test.context.TestConfiguration;

/**
 * MVC slice tests: real security filter chain + real JWT validator with a locally generated key,
 * mocked services/DB. Proves 401/403 shapes, validation, health anonymity and that identity fields
 * in request bodies are ignored.
 */
@WebMvcTest(controllers = {
        AccountController.class,
        WorkspaceController.class,
        DeviceController.class,
        EntitlementController.class,
        AuditController.class,
        HealthController.class
})
@Import({SecurityConfig.class, DeviceSessionWebConfig.class, SecuritySliceTest.JwtTestConfig.class})
class SecuritySliceTest {

    private static final String ISSUER = "http://127.0.0.1:8180/realms/fitnessanalyzer";
    private static final String AUDIENCE = "fitnessanalyzer-cloud-api";
    private static final String SUBJECT = "subject-a";
    private static final UUID ACCOUNT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID WORKSPACE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final Instant NOW = Instant.parse("2026-12-05T07:00:00Z");
    private static final Account ACCOUNT = new Account(ACCOUNT_ID, "a@example.test", "Account A",
            "ACTIVE", "zh-CN", "Asia/Shanghai", NOW, NOW);
    private static final Workspace WORKSPACE = new Workspace(WORKSPACE_ID, "ws-slice-test",
            ACCOUNT_ID, "Slice Workspace", 1, "ACTIVE", "OWNER", NOW, NOW, null);
    private static final String DEVICE_KEY = "6f1f7c2a-0f5c-4d8d-9c31-2c3e1a4b5d6e";
    private static final UUID DEVICE_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SESSION_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final DeviceSession DEVICE_SESSION = new DeviceSession(SESSION_ID, DEVICE_ID,
            ACCOUNT_ID, WORKSPACE_ID, "https://issuer.test", "sid-slice", SUBJECT, "ACTIVE", NOW, NOW,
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
    private DeviceService deviceService;
    @MockitoBean
    private DeviceSessionService deviceSessionService;
    @MockitoBean
    private com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository guards;
    @MockitoBean
    private EntitlementService entitlementService;
    @MockitoBean
    private AuditQueryService auditQueryService;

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
        lenient().when(workspaceService.list(any())).thenReturn(List.of(WORKSPACE));
        lenient().when(deviceSessionService.enforce(any(), any(), any(), any())).thenAnswer(invocation -> {
            String deviceKey = invocation.getArgument(2);
            if (deviceKey == null || deviceKey.isBlank()) {
                throw ApiException.deviceNotActive();
            }
            return DEVICE_SESSION;
        });
        lenient().when(auditQueryService.page(any(), any(), any()))
                .thenReturn(new PagedResponse<>(List.of(), 0, 20, 0));
    }

    private static String validToken() {
        return token(List.of(AUDIENCE), ISSUER, Instant.now().plusSeconds(300), SUBJECT);
    }

    private static String token(List<String> audience, String issuer, Instant expiresAt, String subject) {
        return token(audience, issuer, Instant.now().minusSeconds(10), expiresAt, subject);
    }

    private static String token(List<String> audience, String issuer, Instant issuedAt, Instant expiresAt,
            String subject) {
        JwtClaimsSet.Builder builder = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(subject)
                .claim("sid", "sid-slice")
                .issuedAt(issuedAt)
                .expiresAt(expiresAt);
        if (audience != null) {
            builder.audience(audience);
        }
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId("slice-test").build();
        return encoder.encode(JwtEncoderParameters.from(header, builder.build())).getTokenValue();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    @Test
    void signedTokenWithoutSidCannotReadAccountOrBootstrapDevice() throws Exception {
        var claims=JwtClaimsSet.builder().issuer(ISSUER).subject(SUBJECT).audience(List.of(AUDIENCE))
            .issuedAt(Instant.now().minusSeconds(1)).expiresAt(Instant.now().plusSeconds(300)).build();
        String missingSid=encoder.encode(JwtEncoderParameters.from(
            JwsHeader.with(SignatureAlgorithm.RS256).keyId("slice-test").build(),claims)).getTokenValue();
        mockMvc.perform(get("/v1/accounts/me").header("Authorization",bearer(missingSid)))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("device_not_active"));
        mockMvc.perform(post("/v1/workspaces/"+WORKSPACE_ID+"/devices").header("Authorization",bearer(missingSid))
            .contentType(MediaType.APPLICATION_JSON).content("{\"deviceKey\":\""+DEVICE_KEY+"\",\"name\":\"test\",\"platform\":\"WINDOWS\"}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void tombstonedIdentityCannotUseAccountOrRegistrationExemptions() throws Exception {
        when(guards.blocked(any())).thenReturn(true);
        mockMvc.perform(get("/v1/accounts/me").header("Authorization",bearer(validToken())))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/v1/workspaces").header("Authorization",bearer(validToken()))
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void healthIsAnonymous() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void requestWithoutTokenIs401WithStableErrorBody() throws Exception {
        mockMvc.perform(get("/v1/accounts/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.code").value("unauthenticated"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void malformedBearerTokenIs401() throws Exception {
        mockMvc.perform(get("/v1/accounts/me").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("unauthenticated"));
    }

    @Test
    void expiredTokenIs401() throws Exception {
        String expired = token(List.of(AUDIENCE), ISSUER, Instant.now().minusSeconds(1200),
                Instant.now().minusSeconds(600), SUBJECT);
        mockMvc.perform(get("/v1/accounts/me").header("Authorization", bearer(expired)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("unauthenticated"));
    }

    @Test
    void tokenMissingAudienceIs401() throws Exception {
        String noAudience = token(null, ISSUER, Instant.now().plusSeconds(300), SUBJECT);
        mockMvc.perform(get("/v1/accounts/me").header("Authorization", bearer(noAudience)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("unauthenticated"));
    }

    @Test
    void tokenWithWrongIssuerIs401() throws Exception {
        String wrongIssuer = token(List.of(AUDIENCE), "http://127.0.0.1:9999/realms/evil",
                Instant.now().plusSeconds(300), SUBJECT);
        mockMvc.perform(get("/v1/accounts/me").header("Authorization", bearer(wrongIssuer)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("unauthenticated"));
    }

    @Test
    void authenticatedAccountIsResolvedFromJwtOnly() throws Exception {
        mockMvc.perform(get("/v1/accounts/me").header("Authorization", bearer(validToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ACCOUNT_ID.toString()))
                .andExpect(jsonPath("$.displayName").value("Account A"));

        ArgumentCaptor<Jwt> jwtCaptor = ArgumentCaptor.forClass(Jwt.class);
        verify(accountService).authenticate(jwtCaptor.capture());
        org.assertj.core.api.Assertions.assertThat(jwtCaptor.getValue().getSubject()).isEqualTo(SUBJECT);
    }

    @Test
    void nonMemberWorkspaceReadIs403() throws Exception {
        when(workspaceService.get(any(), eq(WORKSPACE_ID)))
                .thenThrow(ApiException.forbidden("You do not have access to this workspace"));

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID)
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("forbidden"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void requestBodyIdentityFieldsAreIgnoredOnWorkspaceRegistration() throws Exception {
        when(workspaceService.register(any(), any())).thenReturn(new RegisterResult(WORKSPACE, true));
        String attackerId = UUID.randomUUID().toString();
        String body = """
                {
                  "clientWorkspaceId": "ws-slice-register",
                  "displayName": "Slice Register",
                  "schemaVersion": 1,
                  "accountId": "%s",
                  "ownerAccountId": "%s",
                  "role": "OWNER",
                  "subject": "attacker"
                }
                """.formatted(attackerId, attackerId);

        mockMvc.perform(post("/v1/workspaces")
                        .header("Authorization", bearer(validToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.id").value(WORKSPACE_ID.toString()));

        ArgumentCaptor<Account> accountCaptor = ArgumentCaptor.forClass(Account.class);
        ArgumentCaptor<RegisterWorkspaceRequest> requestCaptor =
                ArgumentCaptor.forClass(RegisterWorkspaceRequest.class);
        verify(workspaceService).register(accountCaptor.capture(), requestCaptor.capture());
        org.assertj.core.api.Assertions.assertThat(accountCaptor.getValue().id())
                .isEqualTo(ACCOUNT_ID);
        org.assertj.core.api.Assertions.assertThat(requestCaptor.getValue().clientWorkspaceId())
                .isEqualTo("ws-slice-register");
        org.assertj.core.api.Assertions.assertThat(requestCaptor.getValue().displayName())
                .isEqualTo("Slice Register");
    }

    @Test
    void requestBodyIdentityFieldsAreIgnoredOnAccountUpdate() throws Exception {
        Account updated = new Account(ACCOUNT_ID, ACCOUNT.email(), "New Name", ACCOUNT.status(),
                ACCOUNT.locale(), ACCOUNT.timezone(), ACCOUNT.createdAt(), NOW.plusSeconds(60));
        when(accountService.updateProfile(eq(ACCOUNT), any())).thenReturn(updated);
        String body = """
                {"displayName": "New Name", "accountId": "99999999-9999-9999-9999-999999999999",
                 "role": "ADMIN", "workspaceId": "88888888-8888-8888-8888-888888888888"}
                """;

        mockMvc.perform(patch("/v1/accounts/me")
                        .header("Authorization", bearer(validToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("New Name"));

        ArgumentCaptor<UpdateAccountRequest> requestCaptor =
                ArgumentCaptor.forClass(UpdateAccountRequest.class);
        verify(accountService).updateProfile(eq(ACCOUNT), requestCaptor.capture());
        org.assertj.core.api.Assertions.assertThat(requestCaptor.getValue().displayName())
                .isEqualTo("New Name");
    }

    @Test
    void invalidWorkspacePayloadIs400() throws Exception {
        String body = """
                {"clientWorkspaceId": " ", "displayName": "", "schemaVersion": 0}
                """;
        mockMvc.perform(post("/v1/workspaces")
                        .header("Authorization", bearer(validToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_error"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void nonOwnerUnbindIs403() throws Exception {
        org.mockito.Mockito.doThrow(ApiException.forbidden("Only the workspace owner may perform this operation"))
                .when(workspaceService).unbind(any(), eq(WORKSPACE_ID));

        mockMvc.perform(delete("/v1/workspaces/" + WORKSPACE_ID + "/binding")
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("forbidden"));
    }

    @Test
    void nonMemberDeviceRevokeIs403() throws Exception {
        UUID deviceId = UUID.randomUUID();
        when(deviceService.revoke(any(), eq(WORKSPACE_ID), eq(deviceId)))
                .thenThrow(ApiException.forbidden("You do not have access to this workspace"));

        mockMvc.perform(delete("/v1/workspaces/" + WORKSPACE_ID + "/devices/" + deviceId)
                        .header("Authorization", bearer(validToken())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("forbidden"));
    }

    @Test
    void workspaceRequestWithoutDeviceKeyIs403DeviceNotActive() throws Exception {
        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID)
                        .header("Authorization", bearer(validToken())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("device_not_active"));
    }

    @Test
    void workspaceRequestWithDeviceKeyReachesService() throws Exception {
        when(workspaceService.get(any(), eq(WORKSPACE_ID))).thenReturn(WORKSPACE);

        mockMvc.perform(get("/v1/workspaces/" + WORKSPACE_ID)
                        .header("Authorization", bearer(validToken()))
                        .header("X-Device-Key", DEVICE_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(WORKSPACE_ID.toString()));
    }

    @Test
    void deviceRegistrationIsExemptFromDeviceKeyButStillRequiresJwt() throws Exception {
        Device device = new Device(DEVICE_ID, WORKSPACE_ID, ACCOUNT_ID, DEVICE_KEY, "Laptop",
                "WINDOWS", "ACTIVE", NOW, null);
        when(deviceService.register(any(), eq(WORKSPACE_ID), any(), any()))
                .thenReturn(new DeviceService.Registration(device, DEVICE_SESSION, true, true, false));
        String body = """
                {"deviceKey": "%s", "name": "Laptop", "platform": "WINDOWS",
                 "accountId": "99999999-9999-9999-9999-999999999999", "role": "ADMIN"}
                """.formatted(DEVICE_KEY);

        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/devices")
                        .header("Authorization", bearer(validToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.deviceId").value(DEVICE_ID.toString()))
                .andExpect(jsonPath("$.deviceKey").value(DEVICE_KEY))
                .andExpect(jsonPath("$.sessionId").value(SESSION_ID.toString()))
                .andExpect(jsonPath("$.state").value("ACTIVE"));

        mockMvc.perform(post("/v1/workspaces/" + WORKSPACE_ID + "/devices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deviceRevokeIsExemptFromDeviceKey() throws Exception {
        UUID deviceId = UUID.randomUUID();
        when(deviceService.revoke(any(), eq(WORKSPACE_ID), eq(deviceId)))
                .thenReturn(new Device(deviceId, WORKSPACE_ID, ACCOUNT_ID, DEVICE_KEY, "Laptop",
                        "WINDOWS", "REVOKED", NOW, NOW));

        mockMvc.perform(delete("/v1/workspaces/" + WORKSPACE_ID + "/devices/" + deviceId)
                        .header("Authorization", bearer(validToken())))
                .andExpect(status().isNoContent());
    }

    @Test
    void malformedWorkspaceIdIs400() throws Exception {
        mockMvc.perform(get("/v1/workspaces/not-a-uuid")
                        .header("Authorization", bearer(validToken())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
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

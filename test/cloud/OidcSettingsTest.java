package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.oidc.OidcConfigurationException;
import application.cloud.oidc.OidcSettings;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class OidcSettingsTest {

    @Test
    void defaultsMatchLocalThreePointFourEnvironment() {
        OidcSettings settings = OidcSettings.fromEnvironment(new Properties(), Map.of());
        assertEquals("http://127.0.0.1:8180/realms/fitnessanalyzer", settings.issuer().toString());
        assertEquals("fitnessanalyzer-desktop", settings.clientId());
        assertEquals("http://127.0.0.1:49213/callback", settings.redirectUri().toString());
        assertEquals("http://127.0.0.1:49213/logout", settings.postLogoutRedirectUri().toString());
        assertEquals(List.of("openid", "profile", "email"), settings.scopes());
        assertEquals("http://127.0.0.1:8081", settings.cloudApiBaseUri().toString());
        assertEquals("fitnessanalyzer-cloud-api", settings.cloudApiAudience());
        assertEquals(Duration.ofSeconds(180), settings.loopbackTimeout());
        assertEquals("http://127.0.0.1:8180/realms/fitnessanalyzer/.well-known/openid-configuration",
                settings.discoveryUri().toString());
    }

    @Test
    void environmentVariablesOverrideDefaults() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("FA_OIDC_ISSUER_URI", "https://id.example.test/realms/fa");
        env.put("FA_OIDC_CLIENT_ID", "custom-client");
        env.put("FA_OIDC_REDIRECT_URI", "http://127.0.0.1:52000/callback");
        env.put("FA_OIDC_POST_LOGOUT_REDIRECT_URI", "http://127.0.0.1:52000/logout");
        env.put("FA_OIDC_SCOPES", "openid email");
        env.put("FA_CLOUD_API_BASE_URI", "https://api.example.test/");
        env.put("FA_CLOUD_API_AUDIENCE", "custom-api");
        env.put("FA_OIDC_HTTP_TIMEOUT_MS", "2500");
        env.put("FA_OIDC_LOOPBACK_TIMEOUT_SECONDS", "42");
        env.put("FA_OIDC_DISCOVERY_MAX_ATTEMPTS", "3");
        OidcSettings settings = OidcSettings.fromEnvironment(new Properties(), env);
        assertEquals("https://id.example.test/realms/fa", settings.issuer().toString());
        assertEquals("custom-client", settings.clientId());
        assertEquals(List.of("openid", "email"), settings.scopes());
        assertEquals("https://api.example.test", settings.cloudApiRoot().toString());
        assertEquals(Duration.ofMillis(2500), settings.httpTimeout());
        assertEquals(Duration.ofSeconds(42), settings.loopbackTimeout());
        assertEquals(3, settings.discoveryMaxAttempts());
    }

    @Test
    void systemPropertiesTakePrecedenceOverEnvironment() {
        Properties properties = new Properties();
        properties.setProperty("fa.oidc.issuerUri", "https://props.example.test/realms/fa");
        Map<String, String> env = Map.of("FA_OIDC_ISSUER_URI", "https://env.example.test/realms/fa");
        OidcSettings settings = OidcSettings.fromEnvironment(properties, env);
        assertEquals("https://props.example.test/realms/fa", settings.issuer().toString());
    }

    @Test
    void rejectsNonLoopbackPlainHttpIssuer() {
        assertThrows(OidcConfigurationException.class, () -> new OidcSettings(
                URI.create("http://id.example.test/realms/fa"), "client",
                URI.create("http://127.0.0.1:49213/callback"), null, List.of("openid"),
                URI.create("http://127.0.0.1:8081"), "aud", Duration.ofSeconds(1),
                Duration.ofSeconds(1), 1, Duration.ofMinutes(1)));
    }

    @Test
    void rejectsNonLoopbackRedirect() {
        assertThrows(OidcConfigurationException.class, () -> new OidcSettings(
                URI.create("https://id.example.test/realms/fa"), "client",
                URI.create("https://app.example.test/callback"), null, List.of("openid"),
                URI.create("http://127.0.0.1:8081"), "aud", Duration.ofSeconds(1),
                Duration.ofSeconds(1), 1, Duration.ofMinutes(1)));
    }

    @Test
    void rejectsPlainHttpCloudApiBaseOnNonLoopbackHost() {
        assertThrows(OidcConfigurationException.class, () -> new OidcSettings(
                URI.create("https://id.example.test/realms/fa"), "client",
                URI.create("http://127.0.0.1:49213/callback"), null, List.of("openid"),
                URI.create("http://api.example.test"), "aud", Duration.ofSeconds(1),
                Duration.ofSeconds(1), 1, Duration.ofMinutes(1)));
    }

    @Test
    void requiresOpenIdScope() {
        assertThrows(OidcConfigurationException.class, () -> new OidcSettings(
                URI.create("https://id.example.test/realms/fa"), "client",
                URI.create("http://127.0.0.1:49213/callback"), null, List.of("profile", "email"),
                URI.create("http://127.0.0.1:8081"), "aud", Duration.ofSeconds(1),
                Duration.ofSeconds(1), 1, Duration.ofMinutes(1)));
    }

    @Test
    void invalidNumericEnvironmentValueFailsFast() {
        Map<String, String> env = Map.of("FA_OIDC_HTTP_TIMEOUT_MS", "not-a-number");
        assertThrows(OidcConfigurationException.class, () -> OidcSettings.fromEnvironment(new Properties(), env));
    }

    @Test
    void trailingSlashIssuerIsNormalized() {
        OidcSettings settings = new OidcSettings(
                URI.create("https://id.example.test/realms/fa/"), "client",
                URI.create("http://127.0.0.1:49213/callback"), null, List.of("openid"),
                URI.create("http://127.0.0.1:8081"), "aud", Duration.ofSeconds(1),
                Duration.ofSeconds(1), 1, Duration.ofMinutes(1));
        assertEquals("https://id.example.test/realms/fa", settings.issuer().toString());
        assertTrue(settings.discoveryUri().toString().endsWith("/.well-known/openid-configuration"));
    }
}

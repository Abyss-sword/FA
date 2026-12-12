package com.fitnessanalyzer.cloud.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Keycloak Admin REST API configuration used to terminate real IdP sessions when a
 * device is revoked.
 *
 * <p>The service-account client is created by
 * {@code scripts/dev/Configure-DeviceAdmin.ps1}. The secret is supplied only through
 * the environment ({@code FA_DEVICE_ADMIN_CLIENT_SECRET}); it is never logged or
 * returned by the API. When it is absent, device revocation fails with 503 instead
 * of pretending success.</p>
 */
@ConfigurationProperties(prefix = "fa.keycloak-admin")
public class KeycloakAdminProperties {

    private String baseUrl = "http://127.0.0.1:8180";
    private String realm = "fitnessanalyzer";
    private String clientId = "fitnessanalyzer-device-admin";
    private String clientSecret = "";
    private int timeoutSeconds = 5;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getRealm() {
        return realm;
    }

    public void setRealm(String realm) {
        this.realm = realm;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getClientSecret() {
        return clientSecret;
    }

    public void setClientSecret(String clientSecret) {
        this.clientSecret = clientSecret;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    /** Normalized base URL without trailing slashes. */
    public String normalizedBaseUrl() {
        String value = baseUrl == null ? "" : baseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    public String normalizedRealm() {
        return realm == null ? "" : realm.trim();
    }

    /** Admin-session termination is only possible with an explicit service-account secret. */
    public boolean configured() {
        return !normalizedBaseUrl().isBlank()
                && !normalizedRealm().isBlank()
                && clientId != null && !clientId.isBlank()
                && clientSecret != null && !clientSecret.isBlank();
    }
}

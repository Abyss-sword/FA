package com.fitnessanalyzer.cloud.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OIDC resource-server configuration.
 *
 * <p>All values are supplied by environment variables (see README) and have local-development
 * defaults pointing at the self-hosted Keycloak instance. The issuer is trusted configuration,
 * never a value taken from a request.</p>
 */
@ConfigurationProperties(prefix = "fa.cloud")
public class CloudAuthProperties {

    private String issuerUri = "http://127.0.0.1:8180/realms/fitnessanalyzer";
    private String audience = "fitnessanalyzer-cloud-api";
    private String jwkSetUri = "";

    public String getIssuerUri() {
        return issuerUri;
    }

    public void setIssuerUri(String issuerUri) {
        this.issuerUri = issuerUri;
    }

    public String getAudience() {
        return audience;
    }

    public void setAudience(String audience) {
        this.audience = audience;
    }

    public String getJwkSetUri() {
        return jwkSetUri;
    }

    public void setJwkSetUri(String jwkSetUri) {
        this.jwkSetUri = jwkSetUri;
    }

    /** Issuer without a trailing slash; used for exact issuer comparison and JWKS discovery. */
    public String normalizedIssuer() {
        if (issuerUri == null) {
            return "";
        }
        String value = issuerUri.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    public String resolvedJwkSetUri() {
        if (jwkSetUri != null && !jwkSetUri.isBlank()) {
            return jwkSetUri.trim();
        }
        return normalizedIssuer() + "/protocol/openid-connect/certs";
    }
}

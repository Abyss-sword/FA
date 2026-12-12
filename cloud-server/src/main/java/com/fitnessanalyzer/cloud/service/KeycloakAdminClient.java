package com.fitnessanalyzer.cloud.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.config.KeycloakAdminProperties;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Minimal Keycloak Admin REST client used to terminate one real IdP session.
 *
 * <p>Uses the confidential service-account client created by
 * {@code scripts/dev/Configure-DeviceAdmin.ps1} (client_credentials, with the
 * Keycloak 26.8.2+ {@code kc-admin-api} client scope) and calls
 * {@code DELETE /admin/realms/{realm}/sessions/{sid}} for the JWT {@code sid}
 * claim. A 404 means the session is already gone and is treated as converged;
 * every network, 401/403 or 5xx result is surfaced to the caller so revocation can
 * fail instead of faking success.</p>
 *
 * <p>Secrets, admin tokens and session ids are never logged by this class.</p>
 */
@Component
public class KeycloakAdminClient {

    private final KeycloakAdminProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private volatile CachedToken cachedToken;

    @Autowired
    public KeycloakAdminClient(KeycloakAdminProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    public KeycloakAdminClient(KeycloakAdminProperties properties, ObjectMapper objectMapper,
            HttpClient httpClient) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
    }

    /** True only when a service-account secret is explicitly configured. */
    public boolean isConfigured() {
        return properties.configured();
    }

    /**
     * Terminates one IdP session. Safe to retry: an already-terminated session (404)
     * is treated as success, so a failed batch can be retried idempotently.
     */
    public void terminateSession(String idpSid) {
        if (!isConfigured()) {
            throw new KeycloakAdminException(KeycloakAdminException.Reason.NOT_CONFIGURED, 0);
        }
        if (idpSid == null || idpSid.isBlank()) {
            throw new KeycloakAdminException(KeycloakAdminException.Reason.INVALID_RESPONSE, 0);
        }
        boolean retried = false;
        while (true) {
            String token = accessToken(retried);
            HttpResponse<String> response = deleteSession(idpSid, token);
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return;
            }
            if (status == 404) {
                // Session (or user) already gone: the desired end state is reached.
                return;
            }
            if (status == 401 && !retried) {
                retried = true;
                clearCachedToken();
                continue;
            }
            if (status == 401 || status == 403) {
                throw new KeycloakAdminException(KeycloakAdminException.Reason.UNAUTHORIZED, status);
            }
            throw new KeycloakAdminException(KeycloakAdminException.Reason.SERVER_ERROR, status);
        }
    }

    private HttpResponse<String> deleteSession(String idpSid, String token) {
        URI uri = URI.create(properties.normalizedBaseUrl()
                + "/admin/realms/" + pathSegment(properties.normalizedRealm())
                + "/sessions/" + pathSegment(idpSid));
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(timeoutSeconds()))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token)
                .DELETE()
                .build();
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new KeycloakAdminException(KeycloakAdminException.Reason.NETWORK, 0, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KeycloakAdminException(KeycloakAdminException.Reason.NETWORK, 0, ex);
        }
    }

    public void deleteUser(String subject) {
        adminRequest("DELETE","/users/"+pathSegment(subject));
    }

    /** Snapshot by start time so a delayed retry cannot log out a fresh login. */
    public void terminateUserSessionsBefore(String subject,Instant cutoff) {
        HttpResponse<String> response=adminRequest("GET","/users/"+pathSegment(subject)+"/sessions");
        if(response.statusCode()==404) return;
        try {
            JsonNode entries=objectMapper.readTree(response.body());
            if(!entries.isArray()) throw new KeycloakAdminException(KeycloakAdminException.Reason.INVALID_RESPONSE,0);
            for(JsonNode entry:entries) {
                if(!entry.hasNonNull("id") || !entry.hasNonNull("start"))
                    throw new KeycloakAdminException(KeycloakAdminException.Reason.INVALID_RESPONSE,0);
                if(entry.path("start").asLong()<=cutoff.toEpochMilli()) terminateSession(entry.path("id").asText());
            }
        } catch(IOException failure) {
            throw new KeycloakAdminException(KeycloakAdminException.Reason.INVALID_RESPONSE,0,failure);
        }
    }

    private HttpResponse<String> adminRequest(String method,String resource) {
        if(!isConfigured()) throw new KeycloakAdminException(KeycloakAdminException.Reason.NOT_CONFIGURED,0);
        for(int attempt=0;attempt<2;attempt++) {
            var request=HttpRequest.newBuilder(URI.create(properties.normalizedBaseUrl()+"/admin/realms/"
                +pathSegment(properties.normalizedRealm())+resource))
                .timeout(Duration.ofSeconds(timeoutSeconds())).header("Accept","application/json")
                .header("Authorization","Bearer "+accessToken(attempt>0))
                .method(method,HttpRequest.BodyPublishers.noBody()).build();
            try {
                var response=httpClient.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status=response.statusCode();
                if(status==404 || status>=200 && status<300) return response;
                if(status==401 && attempt==0) { clearCachedToken();continue; }
                throw new KeycloakAdminException(status==401 || status==403
                    ? KeycloakAdminException.Reason.UNAUTHORIZED : KeycloakAdminException.Reason.SERVER_ERROR,status);
            } catch(IOException failure) {
                throw new KeycloakAdminException(KeycloakAdminException.Reason.NETWORK,0,failure);
            } catch(InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new KeycloakAdminException(KeycloakAdminException.Reason.NETWORK,0,failure);
            }
        }
        throw new KeycloakAdminException(KeycloakAdminException.Reason.UNAUTHORIZED,401);
    }

    private String accessToken(boolean forceRefresh) {
        CachedToken current = cachedToken;
        if (!forceRefresh && current != null && current.valid()) {
            return current.token();
        }
        synchronized (this) {
            current = cachedToken;
            if (!forceRefresh && current != null && current.valid()) {
                return current.token();
            }
            CachedToken refreshed = requestToken();
            cachedToken = refreshed;
            return refreshed.token();
        }
    }

    private CachedToken requestToken() {
        String form = "grant_type=client_credentials"
                + "&client_id=" + formValue(properties.getClientId())
                + "&client_secret=" + formValue(properties.getClientSecret());
        URI uri = URI.create(properties.normalizedBaseUrl() + "/realms/"
                + pathSegment(properties.normalizedRealm()) + "/protocol/openid-connect/token");
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(timeoutSeconds()))
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new KeycloakAdminException(KeycloakAdminException.Reason.NETWORK, 0, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KeycloakAdminException(KeycloakAdminException.Reason.NETWORK, 0, ex);
        }
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new KeycloakAdminException(KeycloakAdminException.Reason.UNAUTHORIZED, status);
        }
        if (status < 200 || status >= 300) {
            throw new KeycloakAdminException(KeycloakAdminException.Reason.SERVER_ERROR, status);
        }
        try {
            JsonNode node = objectMapper.readTree(response.body());
            String token = node.path("access_token").asText("");
            long expiresIn = node.path("expires_in").asLong(60);
            if (token.isBlank()) {
                throw new KeycloakAdminException(KeycloakAdminException.Reason.INVALID_RESPONSE, status);
            }
            long cacheSeconds = Math.max(1L, Math.min(expiresIn, 300L) - 10L);
            return new CachedToken(token, Instant.now().plusSeconds(cacheSeconds));
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof KeycloakAdminException admin) {
                throw admin;
            }
            throw new KeycloakAdminException(KeycloakAdminException.Reason.INVALID_RESPONSE, status, ex);
        }
    }

    private void clearCachedToken() {
        synchronized (this) {
            cachedToken = null;
        }
    }

    private int timeoutSeconds() {
        return Math.max(1, Math.min(30, properties.getTimeoutSeconds()));
    }

    private static String pathSegment(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static String formValue(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private record CachedToken(String token, Instant expiresAt) {
        boolean valid() {
            return Instant.now().isBefore(expiresAt);
        }

        @Override
        public String toString() {
            return "CachedToken{***}";
        }
    }
}

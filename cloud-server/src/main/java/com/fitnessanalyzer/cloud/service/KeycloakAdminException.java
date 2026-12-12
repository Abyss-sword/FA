package com.fitnessanalyzer.cloud.service;

/** Failure to terminate a real IdP session; callers must not treat it as success. */
public class KeycloakAdminException extends RuntimeException {

    public enum Reason {
        NOT_CONFIGURED,
        NETWORK,
        UNAUTHORIZED,
        SERVER_ERROR,
        INVALID_RESPONSE
    }

    private final Reason reason;
    private final int statusCode;

    public KeycloakAdminException(Reason reason, int statusCode) {
        super("Keycloak admin operation failed: " + reason + (statusCode > 0 ? " (HTTP " + statusCode + ")" : ""));
        this.reason = reason;
        this.statusCode = statusCode;
    }

    public KeycloakAdminException(Reason reason, int statusCode, Throwable cause) {
        super("Keycloak admin operation failed: " + reason + (statusCode > 0 ? " (HTTP " + statusCode + ")" : ""),
                cause);
        this.reason = reason;
        this.statusCode = statusCode;
    }

    public Reason reason() {
        return reason;
    }

    public int statusCode() {
        return statusCode;
    }
}

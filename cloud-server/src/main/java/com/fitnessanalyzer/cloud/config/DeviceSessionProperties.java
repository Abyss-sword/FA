package com.fitnessanalyzer.cloud.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Device-session policy. The TTL is an idle deadline renewed by authenticated use. */
@ConfigurationProperties(prefix = "fa.device-session")
public class DeviceSessionProperties {

    private long ttlSeconds = 604_800L;

    public long getTtlSeconds() {
        return ttlSeconds;
    }

    public void setTtlSeconds(long ttlSeconds) {
        this.ttlSeconds = ttlSeconds;
    }

    /** Validated TTL; misconfiguration fails fast instead of silently shortening sessions. */
    public long validatedTtlSeconds() {
        if (ttlSeconds < 60 || ttlSeconds > 31_536_000L) {
            throw new IllegalStateException("fa.device-session.ttl-seconds must be 60..31536000");
        }
        return ttlSeconds;
    }
}

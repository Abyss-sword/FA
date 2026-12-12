package com.fitnessanalyzer.cloud.config;

import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

/** Production cannot fall back to the localhost demonstration credentials or HTTP. */
@Configuration
@Profile("prod")
public class ProductionConfiguration {
    private final Environment env;
    public ProductionConfiguration(Environment env) { this.env=env; }
    @PostConstruct void validate() {
        for(String key:new String[]{"FA_OIDC_ISSUER_URI","FA_DEVICE_ADMIN_BASE_URL"})
            if(!env.getRequiredProperty(key).startsWith("https://")) throw new IllegalStateException(key+" requires HTTPS");
        for(String key:new String[]{"FA_CLOUD_DB_PASSWORD","FA_DEVICE_ADMIN_CLIENT_SECRET"}) {
            String value=env.getRequiredProperty(key);
            if(value.length()<32 || value.contains("dev_password")) throw new IllegalStateException(key+" requires a unique production secret");
        }
        if(!env.getRequiredProperty("FA_CLOUD_DB_URL").contains("sslmode=verify-full"))
            throw new IllegalStateException("Production PostgreSQL requires verified TLS");
    }
}

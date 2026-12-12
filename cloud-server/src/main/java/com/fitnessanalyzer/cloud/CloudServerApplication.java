package com.fitnessanalyzer.cloud;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * FitnessAnalyzer cloud-server MVP (3.4-B).
 *
 * <p>This service is a local-development authentication/authorization skeleton. It stores no
 * health data, exposes no sync/backup/payment endpoints and is not intended for public
 * deployment. All identity is derived from a validated OIDC JWT.</p>
 */
@SpringBootApplication
public class CloudServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(CloudServerApplication.class, args);
    }
}

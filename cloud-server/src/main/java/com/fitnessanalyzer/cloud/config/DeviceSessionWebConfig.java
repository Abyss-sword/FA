package com.fitnessanalyzer.cloud.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers the device-session guard for workspace-scoped API paths only. */
@Configuration
@org.springframework.scheduling.annotation.EnableScheduling
@EnableConfigurationProperties({KeycloakAdminProperties.class, DeviceSessionProperties.class,
        com.fitnessanalyzer.cloud.backup.BackupProperties.class,
        com.fitnessanalyzer.cloud.sync.SyncProperties.class})
public class DeviceSessionWebConfig implements WebMvcConfigurer {

    private final DeviceSessionInterceptor deviceSessionInterceptor;

    public DeviceSessionWebConfig(DeviceSessionInterceptor deviceSessionInterceptor) {
        this.deviceSessionInterceptor = deviceSessionInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(deviceSessionInterceptor)
                .addPathPatterns("/v1/**");
    }
}
package com.example.heartlink.common.retention;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableConfigurationProperties(RetentionProperties.class)
public class RetentionCleanupConfig {

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "app.retention.cleanup-enabled", havingValue = "true", matchIfMissing = true)
    static class SchedulingConfig {
    }
}


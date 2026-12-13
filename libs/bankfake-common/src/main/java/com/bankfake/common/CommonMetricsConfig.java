package com.bankfake.common;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.metrics.MeterRegistryCustomizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

/** Adiciona a tag comum {@code service} a todas as métricas. */
@AutoConfiguration
@ConditionalOnClass(MeterRegistry.class)
public class CommonMetricsConfig {

    @Bean
    MeterRegistryCustomizer<MeterRegistry> commonServiceTag(
            @Value("${spring.application.name:unknown}") String service) {
        return registry -> registry.config().commonTags("service", service);
    }
}

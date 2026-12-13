package com.bankfake.ops.fault;

import com.bankfake.ops.fault.FaultDescriptor.Profile;
import java.util.Set;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration
class FakeHandlersConfig {

    @Bean
    FakeFaultHandler redisDown() {
        return new FakeFaultHandler("redis-down", Profile.lite, Set.of("container:redis"));
    }

    @Bean
    FakeFaultHandler kafkaDown() {
        return new FakeFaultHandler("kafka-down", Profile.full, Set.of("container:kafka"));
    }

    @Bean
    FakeFaultHandler circuitBreakerOpen() {
        return new FakeFaultHandler("circuit-breaker-open", Profile.full, Set.of("outbound:fraud"));
    }

    @Bean
    FakeFaultHandler retryStorm() {
        return new FakeFaultHandler("retry-storm", Profile.full, Set.of("outbound:fraud", "retry:fraud"));
    }
}

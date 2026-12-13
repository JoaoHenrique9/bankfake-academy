package com.bankfake.chaos;

import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Liga o agente de caos em aplicações servlet (o gateway reativo ignora). Desliga com bankfake.chaos.enabled=false. */
@AutoConfiguration(afterName = "io.github.resilience4j.springboot3.retry.autoconfigure.RetryAutoConfiguration")
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnProperty(prefix = "bankfake.chaos", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ChaosProperties.class)
public class ChaosAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    RuleRegistry ruleRegistry() {
        return new RuleRegistry();
    }

    @Bean
    ChaosTokenFilter chaosTokenFilter(ChaosProperties properties, Environment env) {
        String token = properties.getToken();
        if (token == null || token.isBlank()) {
            token = env.getProperty("CHAOS_TOKEN", "");
        }
        return new ChaosTokenFilter(token);
    }

    @Bean
    InboundChaosFilter inboundChaosFilter(RuleRegistry registry, ObjectProvider<MeterRegistry> meters) {
        return new InboundChaosFilter(registry, meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    OutboundChaosInterceptor outboundChaosInterceptor(RuleRegistry registry, ObjectProvider<MeterRegistry> meters) {
        return new OutboundChaosInterceptor(registry, meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    ChaosRestClientCustomizer chaosRestClientCustomizer(OutboundChaosInterceptor interceptor) {
        return new ChaosRestClientCustomizer(interceptor);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RetryRegistry.class)
    static class RetryStormConfiguration {

        @Bean
        @ConditionalOnBean(RetryRegistry.class)
        RetryStormFault retryStormFault(RetryRegistry retryRegistry) {
            return new RetryStormFault(retryRegistry);
        }
    }

    @Bean
    ChaosController chaosController(RuleRegistry registry, ObjectProvider<JvmFault> jvmFaults) {
        return new ChaosController(registry, jvmFaults);
    }
}

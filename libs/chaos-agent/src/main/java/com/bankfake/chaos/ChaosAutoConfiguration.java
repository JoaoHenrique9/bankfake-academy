package com.bankfake.chaos;

import com.bankfake.chaos.jvm.ConnectionPoolFault;
import com.bankfake.chaos.jvm.ConsumerChaos;
import com.bankfake.chaos.jvm.ConsumerFailureFault;
import com.bankfake.chaos.jvm.ConsumerLagFault;
import com.bankfake.chaos.jvm.CpuSpikeFault;
import com.bankfake.chaos.jvm.DeadlockFault;
import com.bankfake.chaos.jvm.MemoryLeakFault;
import com.bankfake.chaos.jvm.ThreadExhaustionFault;
import io.github.resilience4j.retry.RetryRegistry;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
@AutoConfiguration(afterName = {
        "io.github.resilience4j.springboot3.retry.autoconfigure.RetryAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration",
        "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration"})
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
    MemoryLeakFault memoryLeakFault() {
        return new MemoryLeakFault();
    }

    @Bean
    CpuSpikeFault cpuSpikeFault() {
        return new CpuSpikeFault();
    }

    @Bean
    ThreadExhaustionFault threadExhaustionFault(Environment environment) {
        return new ThreadExhaustionFault(environment.getProperty("server.tomcat.threads.max", Integer.class, 200));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(DataSource.class)
    static class ConnectionPoolConfiguration {

        @Bean
        ConnectionPoolFault connectionPoolFault(DataSource dataSource) {
            return new ConnectionPoolFault(dataSource);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(JdbcTemplate.class)
    @ConditionalOnBean({JdbcTemplate.class, PlatformTransactionManager.class})
    @ConditionalOnProperty("bankfake.chaos.deadlock.table")
    static class DeadlockConfiguration {

        @Bean
        DeadlockFault deadlockFault(JdbcTemplate jdbc, PlatformTransactionManager txManager,
                                    ObjectProvider<MeterRegistry> meters, Environment env) {
            return new DeadlockFault(jdbc, new TransactionTemplate(txManager),
                    env.getRequiredProperty("bankfake.chaos.deadlock.table"),
                    meters.getIfAvailable(SimpleMeterRegistry::new));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(KafkaListenerEndpointRegistry.class)
    static class ConsumerChaosConfiguration {

        @Bean
        ConsumerFailureFault consumerFailureFault() {
            return new ConsumerFailureFault();
        }

        @Bean
        ConsumerLagFault consumerLagFault() {
            return new ConsumerLagFault();
        }

        /** Boot aplica o único RecordInterceptor à fábrica de listeners, sem trocar o CommonErrorHandler do serviço. */
        @Bean
        ConsumerChaos consumerChaos(ConsumerFailureFault failure, ConsumerLagFault lag) {
            return new ConsumerChaos(failure, lag);
        }
    }

    @Bean
    ChaosController chaosController(RuleRegistry registry, ObjectProvider<JvmFault> jvmFaults) {
        return new ChaosController(registry, jvmFaults);
    }
}

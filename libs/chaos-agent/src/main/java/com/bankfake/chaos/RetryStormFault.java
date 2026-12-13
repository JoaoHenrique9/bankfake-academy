package com.bankfake.chaos;

import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import java.time.Duration;
import java.util.Map;

/**
 * Retry storm: troca o retry {@code fraud} por 10 tentativas sem espera, multiplicando as chamadas ao
 * fraud-service. {@link #stop()} restaura a configuração original.
 */
public class RetryStormFault implements JvmFault {

    static final String RETRY_NAME = "fraud";
    static final int STORM_ATTEMPTS = 10;

    private final RetryRegistry registry;
    private RetryConfig original;

    public RetryStormFault(RetryRegistry registry) {
        this.registry = registry;
    }

    @Override
    public String kind() {
        return "retry-storm";
    }

    @Override
    public synchronized void start(Map<String, String> params) {
        if (original == null) { // idempotente: um segundo start não sobrescreve a config guardada
            original = registry.retry(RETRY_NAME).getRetryConfig();
        }
        registry.replace(RETRY_NAME, Retry.of(RETRY_NAME,
                RetryConfig.custom().maxAttempts(STORM_ATTEMPTS).waitDuration(Duration.ZERO).build()));
    }

    @Override
    public synchronized void stop() {
        if (original == null) {
            return;
        }
        registry.replace(RETRY_NAME, Retry.of(RETRY_NAME, original));
        original = null;
    }

    @Override
    public synchronized boolean active() {
        return original != null;
    }
}

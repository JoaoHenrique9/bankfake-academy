package com.bankfake.account.config;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Configuration;

/**
 * Redis é cache, não fonte de verdade. Com o Redis fora do ar, a leitura cai no Postgres e o evict
 * depois do commit não transforma um débito/crédito já gravado em 500 (o transfer-service trataria
 * esse 500 como débito ambíguo). O sinal continua visível: log WARN e o contador bankfake.cache.errors.
 */
@Configuration
public class CacheConfig implements CachingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(CacheConfig.class);

    private final MeterRegistry meters;

    public CacheConfig(MeterRegistry meters) {
        this.meters = meters;
    }

    @Override
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            @Override
            public void handleCacheGetError(RuntimeException e, Cache cache, Object key) {
                record("get", e, cache, key);
            }

            @Override
            public void handleCachePutError(RuntimeException e, Cache cache, Object key, Object value) {
                record("put", e, cache, key);
            }

            @Override
            public void handleCacheEvictError(RuntimeException e, Cache cache, Object key) {
                record("evict", e, cache, key);
            }

            @Override
            public void handleCacheClearError(RuntimeException e, Cache cache) {
                record("clear", e, cache, null);
            }
        };
    }

    private void record(String operation, RuntimeException e, Cache cache, Object key) {
        meters.counter("bankfake.cache.errors", "cache", cache.getName(), "operation", operation).increment();
        log.warn("Falha no cache {} ({}) para a chave {}: {}", cache.getName(), operation, key, e.toString());
    }
}

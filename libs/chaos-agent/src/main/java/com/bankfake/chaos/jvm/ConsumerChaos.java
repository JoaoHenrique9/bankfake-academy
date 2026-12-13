package com.bankfake.chaos.jvm;

import java.util.Objects;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.listener.RecordInterceptor;

/**
 * Interceptor de registros que aplica as falhas de consumidor. Não substitui o tratador de erros do serviço: a
 * exceção lançada aqui passa pelo {@code CommonErrorHandler} (retries e DLQ).
 */
public class ConsumerChaos implements RecordInterceptor<Object, Object> {

    private static final Logger log = LoggerFactory.getLogger(ConsumerChaos.class);
    private static final long SLICE_MS = 50;

    private final ConsumerFailureFault failure;
    private final ConsumerLagFault lag;

    public ConsumerChaos(ConsumerFailureFault failure, ConsumerLagFault lag) {
        this.failure = Objects.requireNonNull(failure);
        this.lag = Objects.requireNonNull(lag);
    }

    @Override
    public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                    Consumer<Object, Object> consumer) {
        if (lag.active()) {
            sleepWhileActive(lag.delayMs());
        }
        if (failure.active()) {
            log.warn("chaos_consumer_failure topic={} partition={} offset={}", record.topic(), record.partition(),
                    record.offset());
            throw new IllegalStateException("Falha injetada no consumidor (chaos consumer-failure)");
        }
        return record;
    }

    private void sleepWhileActive(long delayMs) {
        long deadline = System.nanoTime() + delayMs * 1_000_000L;
        try {
            while (lag.active()) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0) {
                    return;
                }
                Thread.sleep(Math.min(SLICE_MS, remainingMs));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

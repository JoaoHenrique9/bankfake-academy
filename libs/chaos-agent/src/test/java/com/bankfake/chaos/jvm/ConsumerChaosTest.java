package com.bankfake.chaos.jvm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class ConsumerChaosTest {

    private final ConsumerFailureFault failure = new ConsumerFailureFault();
    private final ConsumerLagFault lag = new ConsumerLagFault();
    private final ConsumerChaos chaos = new ConsumerChaos(failure, lag);
    private final ConsumerRecord<Object, Object> record = new ConsumerRecord<>("transfer-events", 0, 0L, "k", "v");

    @Test
    void failureThrowsAndLagSleeps() {
        assertThat(chaos.intercept(record, null)).isSameAs(record);

        failure.start(Map.of());
        assertThat(failure.active()).isTrue();
        assertThatThrownBy(() -> chaos.intercept(record, null)).isInstanceOf(IllegalStateException.class);
        failure.stop();
        assertThat(failure.active()).isFalse();
        assertThat(chaos.intercept(record, null)).isSameAs(record);

        lag.start(Map.of("delayMs", "500"));
        assertThat(lag.active()).isTrue();
        long start = System.nanoTime();
        assertThat(chaos.intercept(record, null)).isSameAs(record);
        assertThat((System.nanoTime() - start) / 1_000_000).isGreaterThanOrEqualTo(450);
        lag.stop();
        assertThat(lag.active()).isFalse();

        start = System.nanoTime();
        chaos.intercept(record, null);
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(300);
    }

    @Test
    void lagDefaultsToTwoSeconds() {
        lag.start(Map.of());
        assertThat(lag.delayMs()).isEqualTo(2000);
    }

    @Test
    void startOnActiveLagKeepsOriginalDelay() {
        lag.start(Map.of("delayMs", "700"));
        lag.start(Map.of("delayMs", "10"));
        assertThat(lag.delayMs()).isEqualTo(700);
        lag.stop();
        lag.start(Map.of("delayMs", "10"));
        assertThat(lag.delayMs()).isEqualTo(10);
    }
}

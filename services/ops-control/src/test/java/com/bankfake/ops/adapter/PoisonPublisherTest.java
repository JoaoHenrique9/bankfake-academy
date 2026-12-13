package com.bankfake.ops.adapter;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

class PoisonPublisherTest {

    @Test
    @SuppressWarnings("unchecked")
    void publishesInvalidJsonWithPoisonKeys() {
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(eq("transfer-events"), org.mockito.ArgumentMatchers.anyString(),
                eq("{\"not\":\"a transfer event\"")))
                .thenReturn(CompletableFuture.completedFuture(null));

        new PoisonPublisher(kafka).publish(3);

        verify(kafka, times(1)).send("transfer-events", "poison-1", "{\"not\":\"a transfer event\"");
        verify(kafka, times(1)).send("transfer-events", "poison-2", "{\"not\":\"a transfer event\"");
        verify(kafka, times(1)).send("transfer-events", "poison-3", "{\"not\":\"a transfer event\"");
    }

    @Test
    @SuppressWarnings("unchecked")
    void synchronousKafkaExceptionIsWrapped() {
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(eq("transfer-events"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new org.apache.kafka.common.KafkaException("broker fora"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new PoisonPublisher(kafka).publish(2))
                .isExactlyInstanceOf(AdapterException.class)
                .hasCauseInstanceOf(org.apache.kafka.common.KafkaException.class);
    }
}

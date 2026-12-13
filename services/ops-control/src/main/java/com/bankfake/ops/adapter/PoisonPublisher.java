package com.bankfake.ops.adapter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Publica mensagens venenosas (JSON inválido) em {@code transfer-events}. */
@Component
public class PoisonPublisher {

    private static final Logger log = LoggerFactory.getLogger(PoisonPublisher.class);
    static final String TOPIC = "transfer-events";
    static final String POISON = "{\"not\":\"a transfer event\"";

    private final KafkaTemplate<String, String> kafka;

    public PoisonPublisher(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    public void publish(int count) {
        try {
            List<CompletableFuture<?>> sends = new ArrayList<>();
            for (int i = 1; i <= count; i++) {
                sends.add(kafka.send(TOPIC, "poison-" + i, POISON));
            }
            CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new AdapterException("falha ao publicar mensagens venenosas no Kafka", e);
        }
        log.info("{} mensagens venenosas publicadas em {}", count, TOPIC);
    }
}

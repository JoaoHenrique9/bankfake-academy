package com.bankfake.transfer.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "bankfake.profile", havingValue = "full", matchIfMissing = true)
public class KafkaTransferEventPublisher implements TransferEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaTransferEventPublisher.class);

    private final KafkaTemplate<String, Object> kafka;

    public KafkaTransferEventPublisher(KafkaTemplate<String, Object> kafka) {
        this.kafka = kafka;
    }

    /** Chave = conta de origem (ordenação por conta). Falha de publicação é logada e não derruba a transferência. */
    @Override
    public void publish(TransferEvent event) {
        try {
            kafka.send(TOPIC, event.fromAccountId(), event).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("Falha ao publicar evento {} da transferência {}", event.type(), event.transferId(), ex);
                }
            });
        } catch (RuntimeException e) {
            log.error("Falha ao publicar evento {} da transferência {}", event.type(), event.transferId(), e);
        }
    }
}

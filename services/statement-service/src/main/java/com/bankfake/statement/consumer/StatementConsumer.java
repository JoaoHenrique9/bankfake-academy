package com.bankfake.statement.consumer;

import com.bankfake.statement.event.TransferEvent;
import com.bankfake.statement.service.StatementService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class StatementConsumer {

    private static final Logger log = LoggerFactory.getLogger(StatementConsumer.class);

    private final StatementService service;

    public StatementConsumer(StatementService service) {
        this.service = service;
    }

    @KafkaListener(topics = "transfer-events", groupId = "statement-service")
    public void onEvent(TransferEvent event) {
        if (event == null) {
            log.warn("Mensagem inválida ignorada em transfer-events");
            return;
        }
        log.info("Evento recebido eventId={} type={} transferId={}", event.eventId(), event.type(),
                event.transferId());
        service.record(event);
    }
}

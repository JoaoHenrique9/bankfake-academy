package com.bankfake.notification.consumer;

import com.bankfake.notification.config.KafkaErrorConfig;
import com.bankfake.notification.event.TransferEvent;
import com.bankfake.notification.repository.NotificationRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Consome {@code transfer-events} e persiste uma notificação por evento COMPLETED/FAILED (idempotente por eventId).
 *
 * <p>Ponto de injeção de falha (usado nos testes e reaproveitado pelo chaos-agent da Fase 2): a propriedade
 * {@code bankfake.notification.fail-for-event-ids} (lista separada por vírgula, padrão vazio) faz o consumidor
 * lançar {@link IllegalStateException} para os eventIds listados, antes de persistir. A exceção aciona o retry com
 * backoff exponencial e, esgotadas as tentativas, a DLQ (ver {@link KafkaErrorConfig}).
 */
@Component
public class NotificationConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);

    private final NotificationRepository repository;
    private final List<String> failForEventIds;

    public NotificationConsumer(NotificationRepository repository,
            @Value("${bankfake.notification.fail-for-event-ids:}") List<String> failForEventIds) {
        this.repository = repository;
        this.failForEventIds = failForEventIds.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    @KafkaListener(topics = "transfer-events", groupId = "notification-service")
    @Transactional
    public void onEvent(TransferEvent event) {
        if (event == null) {
            log.warn("Mensagem inválida ignorada em transfer-events");
            return;
        }
        if (event.eventId() != null && failForEventIds.contains(event.eventId())) {
            throw new IllegalStateException("Falha injetada para o evento " + event.eventId());
        }
        boolean completed = "COMPLETED".equals(event.type());
        boolean failed = "FAILED".equals(event.type());
        if (!completed && !failed) {
            return;
        }
        String type = completed ? "TRANSFER_COMPLETED" : "TRANSFER_FAILED";
        String message = completed
                ? "Transferência de " + event.amount() + " " + event.currency() + " concluída"
                : "Transferência de " + event.amount() + " " + event.currency() + " falhou";
        int inserted = repository.insertIfAbsent(event.eventId(), event.fromAccountId(), type, message);
        if (inserted == 1) {
            log.info("Notificação enviada para a conta {}: transferência {}", event.fromAccountId(),
                    completed ? "concluída" : "falhou");
        }
    }
}

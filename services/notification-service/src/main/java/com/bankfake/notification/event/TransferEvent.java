package com.bankfake.notification.event;

import java.math.BigDecimal;
import java.time.Instant;

/** Cópia do contrato publicado por transfer-service em {@code transfer-events}. type: COMPLETED | FAILED. */
public record TransferEvent(String eventId, String type, String transferId, String fromAccountId,
        String toAccountId, BigDecimal amount, String currency, Instant occurredAt) {
}

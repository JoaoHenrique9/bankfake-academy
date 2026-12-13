package com.bankfake.transfer.event;

import java.math.BigDecimal;
import java.time.Instant;

/** Evento publicado em {@code transfer-events}. type: COMPLETED | FAILED. */
public record TransferEvent(String eventId, String type, String transferId, String fromAccountId,
        String toAccountId, BigDecimal amount, String currency, Instant occurredAt) {
}

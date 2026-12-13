package com.bankfake.statement.dto;

import com.bankfake.statement.model.EntryType;
import com.bankfake.statement.model.StatementEntry;
import java.math.BigDecimal;
import java.time.Instant;

public record StatementEntryResponse(String eventId, String accountId, EntryType entryType, BigDecimal amount,
        String transferId, Instant occurredAt) {

    public static StatementEntryResponse from(StatementEntry e) {
        return new StatementEntryResponse(e.getEventId(), e.getAccountId(), e.getEntryType(), e.getAmount(),
                e.getTransferId(), e.getOccurredAt());
    }
}

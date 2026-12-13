package com.bankfake.transfer.dto;

import com.bankfake.transfer.model.Transfer;
import com.bankfake.transfer.model.TransferStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferResponse(UUID id, String fromAccountId, String toAccountId, BigDecimal amount,
        boolean interbank, TransferStatus status, Instant createdAt) {

    public static TransferResponse from(Transfer t) {
        return new TransferResponse(t.getId(), t.getFromAccountId(), t.getToAccountId(), t.getAmount(),
                t.isInterbank(), t.getStatus(), t.getCreatedAt());
    }
}

package com.bankfake.transfer.dto;

import com.bankfake.transfer.model.TransferStatus;
import java.util.UUID;

public record TransferResult(UUID transferId, TransferStatus status) {
}

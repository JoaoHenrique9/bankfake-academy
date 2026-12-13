package com.bankfake.transfer.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record AccountDto(UUID id, String ownerUserId, BigDecimal balance) {
}

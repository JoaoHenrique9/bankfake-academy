package com.bankfake.transfer.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Pedido de transferência. A validação de valor (nulo, &lt;= 0, mais de 2 casas) fica no orquestrador,
 * para valer também fora do controller.
 */
public record TransferRequest(UUID fromAccountId, UUID toAccountId, BigDecimal amount, boolean interbank) {
}

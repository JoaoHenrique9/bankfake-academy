package com.bankfake.transfer.client;

import com.bankfake.common.BusinessRuleException;
import com.bankfake.common.NotFoundException;
import com.bankfake.transfer.dto.AccountDto;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Cliente do account-service. Deliberadamente SEM retry e SEM circuit breaker: débito/crédito não são
 * idempotentes, repetir poderia movimentar o dinheiro duas vezes.
 */
@Component
public class AccountClient {

    private final RestClient client;

    public AccountClient(RestClient.Builder builder, @Value("${bankfake.clients.account.url}") String baseUrl) {
        this.client = HttpClients.build(builder, baseUrl, "account");
    }

    public AccountDto get(UUID id) {
        return client.get().uri("/accounts/{id}", id)
                .retrieve()
                .onStatus(s -> s.value() == HttpStatus.NOT_FOUND.value(), (req, res) -> {
                    throw new NotFoundException("Conta não encontrada: " + id);
                })
                .body(AccountDto.class);
    }

    public AccountDto debit(UUID id, BigDecimal amount) {
        return move(id, "debit", amount);
    }

    public AccountDto credit(UUID id, BigDecimal amount) {
        return move(id, "credit", amount);
    }

    private AccountDto move(UUID id, String operation, BigDecimal amount) {
        return client.post().uri("/accounts/{id}/{op}", id, operation)
                .body(Map.of("amount", amount))
                .retrieve()
                .onStatus(s -> s.value() == HttpStatus.NOT_FOUND.value(), (req, res) -> {
                    throw new NotFoundException("Conta não encontrada: " + id);
                })
                .onStatus(s -> s.value() == HttpStatus.UNPROCESSABLE_ENTITY.value(), (req, res) -> {
                    throw new BusinessRuleException("Saldo insuficiente na conta " + id);
                })
                .body(AccountDto.class);
    }
}

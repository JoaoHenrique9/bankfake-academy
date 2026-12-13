package com.bankfake.transfer.client;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class ExternalBankClient {

    private final RestClient client;

    public ExternalBankClient(RestClient.Builder builder,
            @Value("${bankfake.clients.external-bank.url}") String baseUrl) {
        this.client = HttpClients.build(builder, baseUrl, "externalBank");
    }

    @Retry(name = "externalBank")
    @CircuitBreaker(name = "externalBank")
    public void send(UUID transferId, UUID fromAccountId, UUID toAccountId, BigDecimal amount) {
        client.post().uri("/spi/payments")
                .body(Map.of(
                        "transferId", transferId.toString(),
                        "fromAccountId", fromAccountId.toString(),
                        "toAccountId", toAccountId.toString(),
                        "amount", amount))
                .retrieve()
                .toBodilessEntity();
    }
}

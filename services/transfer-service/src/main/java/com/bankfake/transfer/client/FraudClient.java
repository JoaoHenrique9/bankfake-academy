package com.bankfake.transfer.client;

import com.bankfake.transfer.dto.FraudDecision;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class FraudClient {

    private final RestClient client;

    public FraudClient(RestClient.Builder builder, @Value("${bankfake.clients.fraud.url}") String baseUrl) {
        this.client = HttpClients.build(builder, baseUrl, "fraud");
    }

    @Retry(name = "fraud")
    @CircuitBreaker(name = "fraud")
    public FraudDecision check(UUID accountId, BigDecimal amount) {
        return client.post().uri("/fraud/check")
                .body(Map.of("accountId", accountId.toString(), "amount", amount))
                .retrieve()
                .body(FraudDecision.class);
    }
}

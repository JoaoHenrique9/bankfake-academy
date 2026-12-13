package com.bankfake.transfer;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.bankfake.chaos.Direction;
import com.bankfake.chaos.EndpointRule;
import com.bankfake.chaos.JvmFault;
import com.bankfake.chaos.RuleRegistry;
import com.bankfake.chaos.RuleType;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Falhas de saída (regra OUTBOUND em fraud) e retry storm, contra o contexto real do transfer-service. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChaosOutboundIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));
    static final WireMockServer WIREMOCK = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static final UUID FROM = UUID.randomUUID();
    static final UUID TO = UUID.randomUUID();

    static {
        POSTGRES.start();
        KAFKA.start();
        WIREMOCK.start();
        for (UUID id : List.of(FROM, TO)) {
            String body = "{\"id\":\"" + id + "\",\"ownerUserId\":\"u\",\"balance\":1000.00}";
            WIREMOCK.stubFor(get(urlEqualTo("/accounts/" + id)).willReturn(json(body)));
            WIREMOCK.stubFor(post(urlEqualTo("/accounts/" + id + "/debit")).willReturn(json(body)));
            WIREMOCK.stubFor(post(urlEqualTo("/accounts/" + id + "/credit")).willReturn(json(body)));
        }
        WIREMOCK.stubFor(post(urlPathEqualTo("/fraud/check"))
                .willReturn(json("{\"score\":5,\"decision\":\"APPROVE\"}")));
    }

    static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(String body) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=transfer");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        String wm = "http://localhost:" + WIREMOCK.port();
        registry.add("bankfake.clients.account.url", () -> wm);
        registry.add("bankfake.clients.fraud.url", () -> wm);
        registry.add("bankfake.clients.external-bank.url", () -> wm);
    }

    @Autowired TestRestTemplate rest;
    @Autowired RuleRegistry rules;
    @Autowired CircuitBreakerRegistry circuitBreakers;
    @Autowired MeterRegistry meters;
    @Autowired List<JvmFault> jvmFaults;

    private JvmFault retryStorm() {
        return jvmFaults.stream().filter(f -> f.kind().equals("retry-storm")).findFirst().orElseThrow();
    }

    @BeforeEach
    void reset() {
        rules.clear();
        retryStorm().stop();
        circuitBreakers.circuitBreaker("fraud").reset();
        WIREMOCK.resetRequests();
    }

    @AfterEach
    void cleanUp() {
        rules.clear();
        retryStorm().stop();
    }

    private void fraudUnavailable() {
        rules.put(new EndpointRule("fraud-503", Direction.OUTBOUND, null, "fraud", RuleType.STATUS, 100, 503, 0, 0,
                null));
    }

    private String transfer() {
        ResponseEntity<JsonNode> resp = rest.postForEntity("/transfers",
                Map.of("fromAccountId", FROM.toString(), "toAccountId", TO.toString(), "amount", "10.00",
                        "interbank", false),
                JsonNode.class);
        return resp.getBody().get("status").asText();
    }

    private double injectedCalls() {
        return meters.counter("bankfake.chaos.applied", "rule", "fraud-503", "type", "STATUS").count();
    }

    @Test
    void circuitOpensAfterFraudFailures() {
        fraudUnavailable();

        for (int i = 0; i < 15; i++) {
            assertThat(transfer()).isEqualTo("FAILED");
        }

        assertThat(circuitBreakers.circuitBreaker("fraud").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        WIREMOCK.verify(0, postRequestedFor(urlPathMatching("/accounts/.*/debit")));
        WIREMOCK.verify(0, postRequestedFor(urlPathEqualTo("/fraud/check"))); // a regra responde antes da rede
    }

    @Test
    void retryStormMultipliesFraudCalls() {
        fraudUnavailable();
        double before = injectedCalls();
        assertThat(transfer()).isEqualTo("FAILED");
        assertThat(injectedCalls() - before).isEqualTo(3); // configuração original: 3 tentativas

        circuitBreakers.circuitBreaker("fraud").reset();
        retryStorm().start(Map.of());
        assertThat(retryStorm().active()).isTrue();
        before = injectedCalls();
        assertThat(transfer()).isEqualTo("FAILED");
        assertThat(injectedCalls() - before).isEqualTo(10);

        circuitBreakers.circuitBreaker("fraud").reset();
        retryStorm().stop();
        assertThat(retryStorm().active()).isFalse();
        before = injectedCalls();
        assertThat(transfer()).isEqualTo("FAILED");
        assertThat(injectedCalls() - before).isEqualTo(3);
    }
}

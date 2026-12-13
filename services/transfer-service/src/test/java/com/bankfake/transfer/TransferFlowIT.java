package com.bankfake.transfer;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TransferFlowIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));
    static final WireMockServer WIREMOCK = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static final UUID FROM = UUID.randomUUID();
    static final UUID TO = UUID.randomUUID();
    static final UUID UNKNOWN = UUID.randomUUID();

    static {
        POSTGRES.start();
        KAFKA.start();
        WIREMOCK.start();
        // account-service, fraud-service e banco externo simulados num único WireMock
        for (UUID id : List.of(FROM, TO)) {
            String body = "{\"id\":\"" + id + "\",\"ownerUserId\":\"u\",\"balance\":1000.00}";
            WIREMOCK.stubFor(get(urlEqualTo("/accounts/" + id)).willReturn(json(200, body)));
            WIREMOCK.stubFor(post(urlEqualTo("/accounts/" + id + "/debit")).willReturn(json(200, body)));
            WIREMOCK.stubFor(post(urlEqualTo("/accounts/" + id + "/credit")).willReturn(json(200, body)));
        }
        WIREMOCK.stubFor(get(urlEqualTo("/accounts/" + UNKNOWN)).willReturn(aResponse().withStatus(404)));
        WIREMOCK.stubFor(post(urlPathEqualTo("/fraud/check"))
                .willReturn(json(200, "{\"score\":5,\"decision\":\"APPROVE\"}")));
        WIREMOCK.stubFor(post(urlPathEqualTo("/spi/payments")).willReturn(json(200, "{\"status\":\"ACCEPTED\"}")));
    }

    static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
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

    @Autowired
    TestRestTemplate rest;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void endToEndAgainstRealKafka() throws Exception {
        ResponseEntity<JsonNode> resp = rest.postForEntity("/transfers",
                Map.of("fromAccountId", FROM.toString(), "toAccountId", TO.toString(), "amount", "150.00",
                        "interbank", true),
                JsonNode.class);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resp.getBody().get("status").asText()).isEqualTo("COMPLETED");
        String transferId = resp.getBody().get("transferId").asText();

        WIREMOCK.verify(1, postRequestedFor(urlEqualTo("/accounts/" + FROM + "/debit")));
        WIREMOCK.verify(1, postRequestedFor(urlEqualTo("/accounts/" + TO + "/credit")));
        WIREMOCK.verify(1, postRequestedFor(urlPathEqualTo("/spi/payments")));

        ResponseEntity<JsonNode> got = rest.getForEntity("/transfers/" + transferId, JsonNode.class);
        assertThat(got.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(got.getBody().get("status").asText()).isEqualTo("COMPLETED");

        ConsumerRecord<String, String> record = awaitEvent(transferId);
        assertThat(record.key()).isEqualTo(FROM.toString());
        JsonNode event = mapper.readTree(record.value());
        assertThat(event.get("type").asText()).isEqualTo("COMPLETED");
        assertThat(event.get("fromAccountId").asText()).isEqualTo(FROM.toString());
        assertThat(event.get("toAccountId").asText()).isEqualTo(TO.toString());
        assertThat(event.get("amount").decimalValue()).isEqualByComparingTo("150.00");
        assertThat(event.get("currency").asText()).isEqualTo("BRL");
        assertThat(event.get("eventId").asText()).isNotBlank();
        assertThat(event.get("occurredAt").asText()).isNotBlank();
    }

    @Test
    void unknownAccountReturns404AndSameAccountReturns422() {
        ResponseEntity<String> notFound = rest.postForEntity("/transfers",
                Map.of("fromAccountId", UNKNOWN.toString(), "toAccountId", TO.toString(), "amount", "10.00",
                        "interbank", false),
                String.class);
        assertThat(notFound.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertNoEventForAccount(UNKNOWN);

        ResponseEntity<String> same = rest.postForEntity("/transfers",
                Map.of("fromAccountId", FROM.toString(), "toAccountId", FROM.toString(), "amount", "10.00",
                        "interbank", false),
                String.class);
        assertThat(same.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        assertThat(rest.getForEntity("/transfers/" + UUID.randomUUID(), String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void invalidAmountReturns400ProblemJson() throws Exception {
        ResponseEntity<String> resp = rest.postForEntity("/transfers",
                Map.of("fromAccountId", FROM.toString(), "toAccountId", TO.toString(), "amount", "-5.00",
                        "interbank", false),
                String.class);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getHeaders().getContentType()).isNotNull();
        assertThat(resp.getHeaders().getContentType().toString()).contains("problem+json");
        JsonNode body = mapper.readTree(resp.getBody());
        assertThat(body.get("status").asInt()).isEqualTo(400);
        assertThat(body.get("title").asText()).isEqualTo("Requisição inválida");
        assertThat(body.get("detail").asText()).contains("amount");
    }

    /** Falhas antes de qualquer efeito colateral não publicam evento (a chave do evento é a conta de origem). */
    private void assertNoEventForAccount(UUID accountId) {
        Properties p = new Properties();
        p.put("bootstrap.servers", KAFKA.getBootstrapServers());
        p.put("group.id", "it-" + UUID.randomUUID());
        p.put("auto.offset.reset", "earliest");
        p.put("key.deserializer", StringDeserializer.class.getName());
        p.put("value.deserializer", StringDeserializer.class.getName());
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
            consumer.subscribe(List.of("transfer-events"));
            long deadline = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    assertThat(r.key()).isNotEqualTo(accountId.toString());
                }
            }
        }
    }

    private ConsumerRecord<String, String> awaitEvent(String transferId) throws Exception {
        Properties p = new Properties();
        p.put("bootstrap.servers", KAFKA.getBootstrapServers());
        p.put("group.id", "it-" + UUID.randomUUID());
        p.put("auto.offset.reset", "earliest");
        p.put("key.deserializer", StringDeserializer.class.getName());
        p.put("value.deserializer", StringDeserializer.class.getName());
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
            consumer.subscribe(List.of("transfer-events"));
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> r : records) {
                    if (transferId.equals(mapper.readTree(r.value()).get("transferId").asText())) {
                        return r;
                    }
                }
            }
        }
        throw new AssertionError("Evento da transferência " + transferId + " não chegou ao tópico");
    }
}

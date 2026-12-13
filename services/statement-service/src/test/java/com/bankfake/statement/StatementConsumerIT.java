package com.bankfake.statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.bankfake.statement.dto.StatementEntryResponse;
import com.bankfake.statement.model.EntryType;
import com.bankfake.statement.event.TransferEvent;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StatementConsumerIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.8.1");

    static {
        POSTGRES.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + POSTGRES.getDatabaseName()
                + "?currentSchema=statement");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    TestRestTemplate rest;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    com.bankfake.chaos.jvm.ConsumerLagFault consumerLag;

    private void publish(TransferEvent event) throws Exception {
        publishRaw(event.transferId(), mapper.writeValueAsString(event));
    }

    private void publishRaw(String key, String json) throws Exception {
        DefaultKafkaProducerFactory<String, String> factory = new DefaultKafkaProducerFactory<>(java.util.Map.of(
                "bootstrap.servers", KAFKA.getBootstrapServers(),
                "key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "value.serializer", "org.apache.kafka.common.serialization.StringSerializer"));
        try {
            new KafkaTemplate<>(factory).send("transfer-events", key, json).get();
        } finally {
            factory.destroy();
        }
    }

    private List<StatementEntryResponse> statement(String accountId) {
        ResponseEntity<List<StatementEntryResponse>> resp = rest.exchange("/statements/" + accountId,
                HttpMethod.GET, null, new ParameterizedTypeReference<>() {
                });
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody();
    }

    private static TransferEvent event(String eventId, String type, String from, String to) {
        return new TransferEvent(eventId, type, UUID.randomUUID().toString(), from, to, new BigDecimal("25.50"),
                "BRL", Instant.parse("2026-01-01T12:00:00Z"));
    }

    @Test
    void completedEventCreatesDebitAndCreditEntries() throws Exception {
        String from = "acc-" + UUID.randomUUID();
        String to = "acc-" + UUID.randomUUID();
        publish(event(UUID.randomUUID().toString(), "COMPLETED", from, to));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            List<StatementEntryResponse> debits = statement(from);
            List<StatementEntryResponse> credits = statement(to);
            assertThat(debits).hasSize(1);
            assertThat(debits.get(0).entryType()).isEqualTo(EntryType.DEBIT);
            assertThat(debits.get(0).amount()).isEqualByComparingTo("25.50");
            assertThat(credits).hasSize(1);
            assertThat(credits.get(0).entryType()).isEqualTo(EntryType.CREDIT);
            assertThat(credits.get(0).amount()).isEqualByComparingTo("25.50");
        });
    }

    @Test
    void failedEventCreatesNothing() throws Exception {
        String from = "acc-" + UUID.randomUUID();
        String to = "acc-" + UUID.randomUUID();
        publish(event(UUID.randomUUID().toString(), "FAILED", from, to));
        // lixo antes da sentinela: se ele derrubasse o listener, a sentinela nunca apareceria
        publishRaw("bad", "{isto não é json");
        // o tópico auto-criado tem uma única partição, então a ordem é garantida:
        // quando a sentinela COMPLETED aparece, o FAILED e o lixo já foram processados
        String sFrom = "acc-" + UUID.randomUUID();
        publish(event(UUID.randomUUID().toString(), "COMPLETED", sFrom, "acc-" + UUID.randomUUID()));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(statement(sFrom)).hasSize(1));

        assertThat(statement(from)).isEmpty();
        assertThat(statement(to)).isEmpty();
    }

    @Test
    void duplicateEventIdIsIgnored() throws Exception {
        String from = "acc-" + UUID.randomUUID();
        String to = "acc-" + UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();
        TransferEvent e = event(eventId, "COMPLETED", from, to);
        publish(e);
        publish(e);
        publishRaw("bad", "{isto não é json");
        String sFrom = "acc-" + UUID.randomUUID();
        publish(event(UUID.randomUUID().toString(), "COMPLETED", sFrom, "acc-" + UUID.randomUUID()));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(statement(sFrom)).hasSize(1));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(statement(from)).hasSize(1));
        assertThat(statement(to)).hasSize(1);
    }

    @Test
    void consumerLagChaosDelaysProcessingUntilStopped() throws Exception {
        String from = "acc-" + UUID.randomUUID();
        consumerLag.start(java.util.Map.of("delayMs", "20000"));
        try {
            publish(event(UUID.randomUUID().toString(), "COMPLETED", from, "acc-" + UUID.randomUUID()));
            Thread.sleep(2000);
            assertThat(statement(from)).as("atrasado pelo consumer-lag").isEmpty();
        } finally {
            consumerLag.stop(); // libera o registro preso
        }
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(statement(from)).hasSize(1));
    }
}

package com.bankfake.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bankfake.notification.dto.NotificationResponse;
import com.bankfake.notification.event.TransferEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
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

@AutoConfigureObservability // sem isso o Spring Boot desliga o /actuator/prometheus nos testes
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationConsumerIT {

    static final String POISON_RETRY = "poison-retry-event";
    static final String POISON_METRIC = "poison-metric-event";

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
                + "?currentSchema=notification");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("bankfake.notification.fail-for-event-ids", () -> POISON_RETRY + "," + POISON_METRIC);
    }

    @Autowired
    TestRestTemplate rest;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    MeterRegistry meters;

    @Autowired
    com.bankfake.chaos.jvm.ConsumerFailureFault consumerFailure;

    private void publish(TransferEvent event) throws Exception {
        publishRaw(event.eventId(), mapper.writeValueAsString(event));
    }

    private void publishRaw(String key, String json) throws Exception {
        DefaultKafkaProducerFactory<String, String> factory = new DefaultKafkaProducerFactory<>(Map.of(
                "bootstrap.servers", KAFKA.getBootstrapServers(),
                "key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "value.serializer", "org.apache.kafka.common.serialization.StringSerializer"));
        try {
            new KafkaTemplate<>(factory).send("transfer-events", key, json).get();
        } finally {
            factory.destroy();
        }
    }

    private List<NotificationResponse> notifications(String accountId) {
        ResponseEntity<List<NotificationResponse>> resp = rest.exchange("/notifications?accountId=" + accountId,
                HttpMethod.GET, null, new ParameterizedTypeReference<>() {
                });
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody();
    }

    private static TransferEvent event(String eventId, String type, String from) {
        return new TransferEvent(eventId, type, UUID.randomUUID().toString(), from, "acc-" + UUID.randomUUID(),
                new BigDecimal("25.50"), "BRL", Instant.parse("2026-01-01T12:00:00Z"));
    }

    private double count(String name) {
        var counter = meters.find(name).counter();
        return counter == null ? 0.0 : counter.count();
    }

    /** Lê transfer-events.DLQ (do início) até achar um registro com a chave dada; falha após 30 s. */
    private ConsumerRecord<String, String> awaitDlqRecord(String key) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.<String, Object>of(
                "bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", "dlq-test-" + UUID.randomUUID(),
                "auto.offset.reset", "earliest",
                "key.deserializer", StringDeserializer.class,
                "value.deserializer", StringDeserializer.class))) {
            consumer.subscribe(List.of("transfer-events.DLQ"));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(r.key())) {
                        return r;
                    }
                }
            }
        }
        throw new AssertionError("Nenhum registro com chave " + key + " na DLQ em 30 s");
    }

    @Test
    void completedEventPersistsNotification() throws Exception {
        String from = "acc-" + UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();
        TransferEvent completed = event(eventId, "COMPLETED", from);
        publish(completed);
        publish(completed); // duplicado: idempotente por event_id
        String failedFrom = "acc-" + UUID.randomUUID();
        publish(event(UUID.randomUUID().toString(), "FAILED", failedFrom));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            List<NotificationResponse> list = notifications(from);
            assertThat(list).hasSize(1);
            assertThat(list.get(0).eventId()).isEqualTo(eventId);
            assertThat(list.get(0).accountId()).isEqualTo(from);
            assertThat(list.get(0).type()).isEqualTo("TRANSFER_COMPLETED");
            assertThat(list.get(0).message()).contains("concluída");
            assertThat(notifications(failedFrom)).hasSize(1);
            assertThat(notifications(failedFrom).get(0).type()).isEqualTo("TRANSFER_FAILED");
        });
        assertThat(notifications(from)).hasSize(1);
    }

    @Test
    void processingFailureRetriesThreeTimesThenGoesToDlq() throws Exception {
        double retriesBefore = count("bankfake.kafka.retries");
        double dlqBefore = count("bankfake.dlq");
        String from = "acc-" + UUID.randomUUID();
        publish(event(POISON_RETRY, "COMPLETED", from));

        ConsumerRecord<String, String> dlqRecord = awaitDlqRecord(POISON_RETRY);
        assertThat(dlqRecord.value()).contains(POISON_RETRY);
        assertThat(dlqRecord.partition()).isZero(); // mesma partição do registro original
        assertThat(count("bankfake.kafka.retries") - retriesBefore).isGreaterThanOrEqualTo(3.0);
        assertThat(count("bankfake.dlq") - dlqBefore).isEqualTo(1.0);
        assertThat(notifications(from)).isEmpty();
    }

    @Test
    void malformedJsonGoesToDlqWithoutBlockingNextMessage() throws Exception {
        double retriesBefore = count("bankfake.kafka.retries");
        String badKey = "bad-" + UUID.randomUUID();
        publishRaw(badKey, "{isto não é json");
        String from = "acc-" + UUID.randomUUID();
        publish(event(UUID.randomUUID().toString(), "COMPLETED", from));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(notifications(from)).hasSize(1));
        ConsumerRecord<String, String> dlqRecord = awaitDlqRecord(badKey);
        assertThat(dlqRecord.value()).contains("isto não é json");
        // não-retentável: nenhum retry foi contabilizado para o lixo
        assertThat(count("bankfake.kafka.retries")).isEqualTo(retriesBefore);
    }

    @Test
    void dlqMetricIncrements() throws Exception {
        double dlqBefore = count("bankfake.dlq");
        publish(event(POISON_METRIC, "COMPLETED", "acc-" + UUID.randomUUID()));

        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(count("bankfake.dlq") - dlqBefore).isEqualTo(1.0));

        String prometheus = rest.getForObject("/actuator/prometheus", String.class);
        assertThat(prometheus).contains("bankfake_dlq_total").contains("bankfake_kafka_retries_total");
    }

    @Test
    void consumerFailureChaosGoesThroughRetriesToDlq() throws Exception {
        double retriesBefore = count("bankfake.kafka.retries");
        double dlqBefore = count("bankfake.dlq");
        String from = "acc-" + UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();
        consumerFailure.start(Map.of());
        try {
            publish(event(eventId, "COMPLETED", from));
            ConsumerRecord<String, String> dead = awaitDlqRecord(eventId);
            assertThat(dead.value()).contains(eventId);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(count("bankfake.kafka.retries") - retriesBefore).isGreaterThanOrEqualTo(3);
                assertThat(count("bankfake.dlq") - dlqBefore).isGreaterThanOrEqualTo(1);
            });
            assertThat(notifications(from)).isEmpty();
        } finally {
            consumerFailure.stop();
        }

        String okFrom = "acc-" + UUID.randomUUID();
        publish(event(UUID.randomUUID().toString(), "COMPLETED", okFrom));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(notifications(okFrom)).hasSize(1));
    }
}

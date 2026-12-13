package com.bankfake.ops.fault;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.events.OpsEvents;
import com.bankfake.ops.recovery.MutableClock;
import com.bankfake.ops.recovery.Sleeper;
import com.bankfake.ops.store.ActiveFaultRepository;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Expiração pelo agendador (relógio falso, ciclo de 50 ms) e reconciliação no boot, com o verificador real
 * apontando para um Prometheus WireMock e um {@link Sleeper} que só avança o relógio falso.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ops.expiry.check-interval-ms=50")
@Import({FakeHandlersConfig.class, ExpiryAndStartupTest.TimeConfig.class})
class ExpiryAndStartupTest {

    static final String ERROR_RATIO = "sum(rate(http_server_requests_seconds_count{status=~\"5..\"}[1m]))"
            + " / sum(rate(http_server_requests_seconds_count[1m]))";
    static final String EMPTY = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[]}}";
    static final String FIRING = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":"
            + "[{\"metric\":{\"alertname\":\"RedisDown\",\"familia\":\"causa\"},\"value\":[1,\"1\"]}]}}";
    static final WireMockServer PROMETHEUS = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws IOException, SQLException {
        var file = Files.createTempFile("ops-test-expiry", ".db");
        file.toFile().deleteOnExit();
        String url = "jdbc:sqlite:" + file;
        // deixa duas falhas "órfãs" no SQLite, como se o ops-control tivesse caído no meio
        Flyway.configure().dataSource(url, null, null).load().migrate();
        try (var conn = DriverManager.getConnection(url); var st = conn.createStatement()) {
            st.executeUpdate("INSERT INTO active_faults VALUES ('left-active','redis-down','{\"count\":\"5\"}',"
                    + "1000,NULL,'ACTIVE','{\"checks\":[]}')");
            st.executeUpdate("INSERT INTO active_faults VALUES ('left-correcting','kafka-down','{\"count\":\"5\"}',"
                    + "2000,NULL,'CORRECTING','{\"checks\":[]}')");
        }
        registry.add("ops.db-path", file::toString);
        if (!PROMETHEUS.isRunning()) {
            PROMETHEUS.start();
        }
        registry.add("ops.prometheus.url", () -> "http://localhost:" + PROMETHEUS.port());
    }

    @AfterAll
    static void stopPrometheus() {
        PROMETHEUS.stop();
    }

    @TestConfiguration
    static class TimeConfig {

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock();
        }

        @Bean
        @Primary
        Sleeper fakeSleeper(MutableClock clock) {
            return clock::advance;
        }

        /** Registra quantas reversões já tinham rodado quando o servidor web abriu a porta. */
        @Bean
        WebStartProbe webStartProbe(FakeFaultHandler redisDown, FakeFaultHandler kafkaDown) {
            return new WebStartProbe(redisDown, kafkaDown);
        }
    }

    static class WebStartProbe implements ApplicationListener<WebServerInitializedEvent> {
        final FakeFaultHandler redis;
        final FakeFaultHandler kafka;
        volatile int redisRevertsAtWebStart = -1;
        volatile int kafkaRevertsAtWebStart = -1;

        WebStartProbe(FakeFaultHandler redis, FakeFaultHandler kafka) {
            this.redis = redis;
            this.kafka = kafka;
        }

        @Override
        public void onApplicationEvent(WebServerInitializedEvent event) {
            redisRevertsAtWebStart = redis.reverted.get();
            kafkaRevertsAtWebStart = kafka.reverted.get();
        }
    }

    @MockitoBean DockerGateway docker;
    @MockitoSpyBean OpsEvents events;
    @Autowired FaultService service;
    @Autowired ActiveFaultRepository repository;
    @Autowired MutableClock clock;
    @Autowired WebStartProbe probe;
    @Autowired FakeFaultHandler redisDown;

    @BeforeEach
    void settle() {
        when(docker.isHealthy(anyString())).thenReturn(true);
        stub("ALERTS{alertstate=\"firing\",familia=\"causa\"}", EMPTY);
        stub(ERROR_RATIO, EMPTY);
        await().untilAsserted(() -> assertThat(service.active()).isEmpty());
    }

    private static void stub(String promql, String body) {
        PROMETHEUS.stubFor(get(urlPathEqualTo("/api/v1/query")).withQueryParam("query", equalTo(promql))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(body)));
    }

    private List<String> eventsFor(String activeId) {
        return Mockito.mockingDetails(events).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("publish"))
                .filter(i -> ((ActiveFault) i.getArgument(1)).id().equals(activeId))
                .map(i -> (String) i.getArgument(0)).distinct().toList();
    }

    @Test
    void startupRevertsLeftoverActiveFaults() {
        // as duas linhas (ACTIVE e CORRECTING) já tinham sido revertidas quando o servidor web abriu a porta
        assertThat(probe.redisRevertsAtWebStart).isEqualTo(1);
        assertThat(probe.kafkaRevertsAtWebStart).isEqualTo(1);
        await().untilAsserted(() -> {
            assertThat(repository.findById("left-active").orElseThrow().getState()).isEqualTo(FaultState.RECOVERED);
            assertThat(repository.findById("left-correcting").orElseThrow().getState())
                    .isEqualTo(FaultState.RECOVERED);
        });
    }

    @Test
    void expiredFaultIsCorrectedByScheduler() {
        ActiveFault fault = service.inject("redis-down", Map.of(), 60);
        int before = redisDown.reverted.get();

        // antes de expirar, o agendador (50 ms) não toca na falha
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            assertThat(repository.findById(fault.id()).orElseThrow().getState()).isEqualTo(FaultState.ACTIVE);
            assertThat(redisDown.reverted.get()).isEqualTo(before);
        });

        clock.advance(Duration.ofSeconds(61));

        await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                .isEqualTo(FaultState.RECOVERED));
        assertThat(redisDown.reverted.get()).isEqualTo(before + 1);
        assertThat(eventsFor(fault.id())).containsExactly("fault.injected", "fault.correcting", "fault.recovered");
        assertThat(repository.findById(fault.id()).orElseThrow().getRecoveryJson())
                .contains("containers").contains("error_rate").contains("cause_alerts");
    }

    @Test
    void expiredFaultThatNeverRecoversEmitsRecoveryTimeout() {
        stub("ALERTS{alertstate=\"firing\",familia=\"causa\"}", FIRING);
        ActiveFault fault = service.inject("redis-down", Map.of(), 10);

        clock.advance(Duration.ofSeconds(11));

        await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                .isEqualTo(FaultState.RECOVERY_TIMEOUT));
        assertThat(eventsFor(fault.id())).containsExactly("fault.injected", "fault.correcting",
                "fault.recovery_timeout");
        assertThat(service.active()).isEmpty();
    }

    @Test
    void revertOnAlreadyRecoveredTargetStillEndsRecovered() {
        // o alvo já voltou sozinho: o revert é um no-op idempotente (sem exceção) e a verificação decide
        ActiveFault fault = service.inject("redis-down", Map.of(), null);
        service.correct(fault.id());

        await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                .isEqualTo(FaultState.RECOVERED));
        assertThat(eventsFor(fault.id())).contains("fault.recovered").doesNotContain("fault.failed");
    }
}

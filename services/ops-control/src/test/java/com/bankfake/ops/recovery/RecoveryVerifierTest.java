package com.bankfake.ops.recovery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.fault.ActiveFault;
import com.bankfake.ops.fault.FaultState;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RecoveryVerifierTest {

    static final String RATIO_QUERY = PrometheusClient.ERROR_RATIO_QUERY;
    static final String ALERTS_QUERY = PrometheusClient.CAUSE_ALERTS_QUERY;
    static final String EMPTY = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[]}}";

    WireMockServer prometheus;
    DockerGateway docker = mock(DockerGateway.class);
    MutableClock clock = new MutableClock();
    AtomicInteger sleeps = new AtomicInteger();
    RecoveryVerifier verifier;
    ActiveFault fault = new ActiveFault("a1", "redis-down", Map.of(), Instant.now(), null,
            FaultState.CORRECTING, ActiveFault.Recovery.empty());

    @BeforeEach
    void setUp() {
        prometheus = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        prometheus.start();
        Sleeper sleeper = d -> {
            sleeps.incrementAndGet();
            clock.advance(d);
        };
        verifier = new RecoveryVerifier(docker, new PrometheusClient("http://localhost:" + prometheus.port()),
                clock, sleeper, "full", List.of("postgres", "redis"), List.of("postgres", "redis", "kafka"),
                180, 5, 3);
        when(docker.isHealthy(anyString())).thenReturn(true);
        stubQuery(RATIO_QUERY, EMPTY);
        stubQuery(ALERTS_QUERY, EMPTY);
    }

    @AfterEach
    void tearDown() {
        prometheus.stop();
    }

    private void stubQuery(String promql, String body) {
        prometheus.stubFor(get(urlPathEqualTo("/api/v1/query"))
                .withQueryParam("query", com.github.tomakehurst.wiremock.client.WireMock.equalTo(promql))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static String vector(String value) {
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":"
                + "[{\"metric\":{},\"value\":[1700000000,\"" + value + "\"]}]}}";
    }

    @Test
    void recoveredAfterThreeGreenReadings() {
        stubQuery(RATIO_QUERY, vector("0.002"));
        List<List<RecoveryCheck>> readings = new ArrayList<>();

        RecoveryResult result = verifier.await(fault, readings::add);

        assertThat(result.ok()).isTrue();
        assertThat(readings).hasSize(3);
        assertThat(sleeps).hasValue(2);
        assertThat(result.checks()).extracting(RecoveryCheck::name)
                .containsExactly("containers", "error_rate", "cause_alerts");
        assertThat(result.checks()).allMatch(RecoveryCheck::ok);
    }

    @Test
    void notRecoveredIfOneReadingRedResetsStreak() {
        // leituras: verde, verde, vermelha, depois verdes: só confirma na 6ª leitura
        when(docker.isHealthy("redis")).thenReturn(true, true, false, true, true, true, true);
        List<List<RecoveryCheck>> readings = new ArrayList<>();

        RecoveryResult result = verifier.await(fault, readings::add);

        assertThat(result.ok()).isTrue();
        assertThat(readings).hasSize(6);
        assertThat(readings.get(2)).filteredOn(c -> c.name().equals("containers"))
                .singleElement().satisfies(c -> {
                    assertThat(c.ok()).isFalse();
                    assertThat(c.value()).contains("redis");
                });
    }

    @Test
    void noTrafficCountsAsOkForErrorRate() {
        RecoveryResult result = verifier.await(fault);

        assertThat(result.ok()).isTrue();
        assertThat(result.checks()).filteredOn(c -> c.name().equals("error_rate"))
                .singleElement().satisfies(c -> assertThat(c.value()).isEqualTo("sem tráfego"));
    }

    @Test
    void nanRatioCountsAsNoTraffic() {
        stubQuery(RATIO_QUERY, vector("NaN"));

        assertThat(verifier.await(fault).ok()).isTrue();
    }

    @Test
    void errorRatioAtThresholdIsRed() {
        stubQuery(RATIO_QUERY, vector("0.01"));

        RecoveryResult result = verifier.await(fault, Duration.ofSeconds(20), Duration.ofSeconds(5), 3);

        assertThat(result.ok()).isFalse();
        assertThat(result.checks()).filteredOn(c -> c.name().equals("error_rate"))
                .singleElement().satisfies(c -> assertThat(c.ok()).isFalse());
    }

    @Test
    void firingCauseAlertIsRed() {
        stubQuery(ALERTS_QUERY, "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":"
                + "[{\"metric\":{\"alertname\":\"RedisDown\",\"familia\":\"causa\"},\"value\":[1,\"1\"]}]}}");

        RecoveryResult result = verifier.await(fault, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);

        assertThat(result.ok()).isFalse();
        assertThat(result.checks()).filteredOn(c -> c.name().equals("cause_alerts"))
                .singleElement().satisfies(c -> assertThat(c.value()).isEqualTo("RedisDown"));
    }

    @Test
    void prometheusDownIsRedNotException() {
        prometheus.stop();

        RecoveryResult result = verifier.await(fault, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);

        assertThat(result.ok()).isFalse();
        assertThat(result.checks()).filteredOn(c -> !c.name().equals("containers")).allMatch(c -> !c.ok());
    }

    @Test
    void timeoutReturnsNotOkAfterTimeoutOfFakeTime() {
        when(docker.isHealthy("redis")).thenReturn(false);

        Instant start = clock.instant();
        RecoveryResult result = verifier.await(fault);

        assertThat(result.ok()).isFalse();
        assertThat(Duration.between(start, clock.instant())).isEqualTo(Duration.ofSeconds(180));
        assertThat(sleeps).hasValue(36);
    }

    @Test
    void liteProfileChecksOnlyLiteServices() {
        var lite = new RecoveryVerifier(docker, new PrometheusClient("http://localhost:" + prometheus.port()),
                clock, d -> clock.advance(d), "lite", List.of("postgres"), List.of("postgres", "kafka"), 180, 5, 3);
        when(docker.isHealthy("kafka")).thenReturn(false);
        stubQuery(RATIO_QUERY, EMPTY);
        stubQuery(PrometheusClient.CAUSE_ALERTS_LITE_QUERY, EMPTY);

        assertThat(lite.await(fault).ok()).isTrue();
    }

    @Test
    void liteProfileIgnoresAlertsThatOnlyApplyToTheFullProfile() {
        // ServicoOpcionalForaDoAr (perfil=full) fica sempre disparado no lite; se contasse, nada recuperaria nunca
        var lite = new RecoveryVerifier(docker, new PrometheusClient("http://localhost:" + prometheus.port()),
                clock, d -> clock.advance(d), "lite", List.of("postgres"), List.of("postgres", "kafka"), 180, 5, 3);
        assertThat(PrometheusClient.CAUSE_ALERTS_LITE_QUERY).contains("perfil!=\"full\"");
        stubQuery(PrometheusClient.CAUSE_ALERTS_LITE_QUERY, EMPTY);
        stubQuery(ALERTS_QUERY, "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":"
                + "[{\"metric\":{\"alertname\":\"ServicoOpcionalForaDoAr\"},\"value\":[1700000000,\"1\"]}]}}");

        assertThat(lite.await(fault).ok()).isTrue();
        assertThat(verifier.await(fault).ok()).isFalse(); // no full a mesma regra conta
    }
}

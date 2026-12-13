package com.bankfake.chaos;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

class OutboundChaosInterceptorTest {

    private WireMockServer wm;
    private RuleRegistry registry;
    private RestClient client;

    @BeforeEach
    void setUp() {
        wm = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wm.start();
        wm.stubFor(get(urlEqualTo("/x")).willReturn(aResponse().withStatus(200).withBody("ok")));
        registry = new RuleRegistry();
        var interceptor = new OutboundChaosInterceptor(registry, new SimpleMeterRegistry());
        client = RestClient.builder().baseUrl("http://localhost:" + wm.port())
                .requestInterceptor(interceptor).build();
    }

    @AfterEach
    void tearDown() {
        wm.stop();
    }

    private void rule(String target, RuleType type, int status, long latencyMs) {
        registry.put(new EndpointRule("r1", Direction.OUTBOUND, null, target, type, 100, status, latencyMs, 0,
                (Instant) null));
    }

    private String call(String clientName) {
        return client.get().uri("/x").header(OutboundChaosInterceptor.CLIENT_HEADER, clientName)
                .retrieve().body(String.class);
    }

    @Test
    void statusRuleReturnsSyntheticResponseWithoutCallingServer() {
        rule("fraud", RuleType.STATUS, 503, 0);

        assertThatThrownBy(() -> call("fraud")).isInstanceOfSatisfying(HttpServerErrorException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
        wm.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void timeoutRuleThrowsResourceAccessException() {
        rule("fraud", RuleType.TIMEOUT, 0, 10);

        assertThatThrownBy(() -> call("fraud")).isInstanceOf(ResourceAccessException.class);
        wm.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void otherClientsAndUnmarkedCallsPassThroughAndHeaderIsStripped() {
        rule("fraud", RuleType.STATUS, 503, 0);

        assertThat(call("account")).isEqualTo("ok");
        assertThat(client.get().uri("/x").retrieve().body(String.class)).isEqualTo("ok");
        wm.verify(2, getRequestedFor(urlEqualTo("/x")));
        assertThat(wm.getAllServeEvents()).allSatisfy(
                e -> assertThat(e.getRequest().containsHeader(OutboundChaosInterceptor.CLIENT_HEADER)).isFalse());
    }

    @Test
    void latencyRuleDelaysButStillCallsServer() {
        rule("fraud", RuleType.LATENCY, 0, 150);

        long start = System.nanoTime();
        assertThat(call("fraud")).isEqualTo("ok");
        assertThat((System.nanoTime() - start) / 1_000_000).isGreaterThanOrEqualTo(140);
        wm.verify(1, getRequestedFor(urlEqualTo("/x")));
    }
}

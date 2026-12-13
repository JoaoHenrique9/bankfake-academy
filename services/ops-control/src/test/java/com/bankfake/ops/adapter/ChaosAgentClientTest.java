package com.bankfake.ops.adapter;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChaosAgentClientTest {

    WireMockServer server;
    ChaosAgentClient client;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        var props = new AdapterProperties("s3cret",
                Map.of("transfer-service", new AdapterProperties.Service("http://localhost:" + server.port())));
        client = new ChaosAgentClient(props, java.time.Duration.ofMillis(10));
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    private EndpointRule rule() {
        return new EndpointRule("r1", Direction.INBOUND, "POST", "/transfers", RuleType.STATUS,
                30, 500, 0, 0, Instant.parse("2026-12-13T10:00:00Z"));
    }

    @Test
    void sendsTokenHeader() {
        server.stubFor(put(urlEqualTo("/chaos/rules/r1")).willReturn(aResponse().withStatus(204)));
        server.stubFor(post(urlEqualTo("/chaos/jvm/cpu-spike")).willReturn(aResponse().withStatus(204)));

        client.putRule("transfer-service", rule());
        client.startJvm("transfer-service", "cpu-spike", Map.of("threads", "2"));

        server.verify(putRequestedFor(urlEqualTo("/chaos/rules/r1"))
                .withHeader("X-Chaos-Token", equalTo("s3cret"))
                .withRequestBody(equalToJson(
                        "{\"id\":\"r1\",\"direction\":\"INBOUND\",\"method\":\"POST\",\"target\":\"/transfers\","
                                + "\"type\":\"STATUS\",\"percent\":30,\"status\":500,\"latencyMs\":0,\"jitterMs\":0,"
                                + "\"expiresAt\":\"2026-12-13T10:00:00Z\"}")));
        server.verify(postRequestedFor(urlEqualTo("/chaos/jvm/cpu-spike"))
                .withHeader("X-Chaos-Token", equalTo("s3cret"))
                .withRequestBody(equalToJson("{\"threads\":\"2\"}")));
    }

    @Test
    void deleteMissingRuleIsNoop() {
        server.stubFor(delete(urlEqualTo("/chaos/rules/nope")).willReturn(aResponse().withStatus(404)));
        server.stubFor(delete(urlEqualTo("/chaos/jvm/deadlock")).willReturn(aResponse().withStatus(404)));
        server.stubFor(delete(urlEqualTo("/chaos")).willReturn(aResponse().withStatus(204)));

        assertThatCode(() -> client.deleteRule("transfer-service", "nope")).doesNotThrowAnyException();
        assertThatCode(() -> client.stopJvm("transfer-service", "deadlock")).doesNotThrowAnyException();
        assertThatCode(() -> client.reset("transfer-service")).doesNotThrowAnyException();
        server.verify(deleteRequestedFor(urlEqualTo("/chaos")).withHeader("X-Chaos-Token", equalTo("s3cret")));
    }

    @Test
    void wrongTokenSurfacesAsAdapterException() {
        server.stubFor(put(urlEqualTo("/chaos/rules/r1")).willReturn(aResponse().withStatus(401)));
        assertThatThrownBy(() -> client.putRule("transfer-service", rule()))
                .isInstanceOf(AdapterException.class).hasMessageContaining("401");
    }

    @Test
    void unknownServiceIsRejected() {
        assertThatThrownBy(() -> client.reset("nao-existe"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(server.getAllServeEvents()).isEmpty();
    }

    @Test
    void revertWaitsForTheServiceToComeBackAfterItRestarted() {
        // OOMKilled no meio da falha: o DELETE cai num processo morto e deve esperar o reinício (a regra some junto)
        server.stubFor(delete(urlEqualTo("/chaos/rules/r1")).inScenario("restart")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER))
                .willSetStateTo("up"));
        server.stubFor(delete(urlEqualTo("/chaos/rules/r1")).inScenario("restart")
                .whenScenarioStateIs("up").willReturn(aResponse().withStatus(404)));

        assertThatCode(() -> client.deleteRule("transfer-service", "r1")).doesNotThrowAnyException();
        server.verify(2, deleteRequestedFor(urlEqualTo("/chaos/rules/r1")));
    }

    @Test
    void revertGivesUpWhenTheServiceNeverComesBack() {
        server.stubFor(delete(urlEqualTo("/chaos/jvm/memory-leak"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> client.stopJvm("transfer-service", "memory-leak"))
                .isInstanceOf(AdapterException.class).hasMessageContaining("falhou");
        server.verify(ChaosAgentClient.REVERT_ATTEMPTS, deleteRequestedFor(urlEqualTo("/chaos/jvm/memory-leak")));
    }

    @Test
    void injectionIsNotRetriedWhenTheConnectionFails() {
        server.stubFor(put(urlEqualTo("/chaos/rules/r1"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> client.putRule("transfer-service", rule())).isInstanceOf(AdapterException.class);
        server.verify(1, putRequestedFor(urlEqualTo("/chaos/rules/r1")));
    }

    @Test
    void revertDoesNotRetryAnErrorResponse() {
        server.stubFor(delete(urlEqualTo("/chaos/rules/r1")).willReturn(aResponse().withStatus(401)));

        assertThatThrownBy(() -> client.deleteRule("transfer-service", "r1"))
                .isInstanceOf(AdapterException.class).hasMessageContaining("401");
        server.verify(1, deleteRequestedFor(urlEqualTo("/chaos/rules/r1")));
    }

    @Test
    void abortAfterAFailedInjectionTriesOnceEvenWhenTheConnectionFails() {
        server.stubFor(delete(urlEqualTo("/chaos/rules/r1"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));
        server.stubFor(delete(urlEqualTo("/chaos/jvm/memory-leak"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> client.abortRule("transfer-service", "r1")).isInstanceOf(AdapterException.class);
        assertThatThrownBy(() -> client.abortJvm("transfer-service", "memory-leak"))
                .isInstanceOf(AdapterException.class);
        server.verify(1, deleteRequestedFor(urlEqualTo("/chaos/rules/r1")));
        server.verify(1, deleteRequestedFor(urlEqualTo("/chaos/jvm/memory-leak")));
    }

    @Test
    void abortTreatsMissingAsDone() {
        server.stubFor(delete(urlEqualTo("/chaos/rules/r1")).willReturn(aResponse().withStatus(404)));

        assertThatCode(() -> client.abortRule("transfer-service", "r1")).doesNotThrowAnyException();
    }
}

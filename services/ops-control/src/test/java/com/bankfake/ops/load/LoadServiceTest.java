package com.bankfake.ops.load;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.adapter.RuleType;
import com.bankfake.ops.events.OpsEvents;
import com.bankfake.ops.fault.FaultConflictException;
import com.bankfake.ops.fault.ProfileGuard;
import com.bankfake.ops.load.LoadConfig.Mix;
import com.bankfake.ops.load.LoadStatus.State;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Motor de verdade contra um gateway WireMock; durações curtas entram direto no LoadConfig, sem passar pela API. */
class LoadServiceTest {

    static final Mix BALANCE_ONLY = new Mix(1, 0, 0, 0, 0);

    WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort()
            .containerThreads(60).asynchronousResponseEnabled(true));
    ChaosAgentClient agent = mock(ChaosAgentClient.class);
    OpsEvents events = mock(OpsEvents.class);
    LoadService service;

    @BeforeEach
    void setUp() {
        server.start();
        server.stubFor(any(anyUrl()).atPriority(10).willReturn(aResponse().withStatus(200)));
        server.stubFor(post(urlEqualTo("/api/accounts")).willReturn(aResponse().withStatus(201).withBody("{\"id\":\"rica\"}")));
        server.stubFor(post(urlEqualTo("/api/accounts")).withRequestBody(containing("sem-saldo")).atPriority(1)
                .willReturn(aResponse().withStatus(201).withBody("{\"id\":\"vazia\"}")));
        service = service("http://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        service.stop();
        server.stop();
    }

    private LoadService service(String gateway) {
        List<String> all = List.of("account-service", "transfer-service");
        return new LoadService(new GatewayClient(gateway), new BaseRules(agent), events,
                new ProfileGuard("full", all, all));
    }

    private static LoadConfig config(int rps, int users, Mix mix, int latency, int error, int business) {
        return new LoadConfig(LoadPattern.CONSTANT, rps, 0, users, 10, mix, latency, error, business);
    }

    private LoadStatus await(Duration limit, Predicate<LoadStatus> until) throws InterruptedException {
        Instant deadline = Instant.now().plus(limit);
        while (Instant.now().isBefore(deadline)) {
            LoadStatus s = service.status().orElseThrow();
            if (until.test(s)) {
                return s;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("condição não atingida; estado: " + service.status());
    }

    @Test
    void runsToTheEndAtTheTargetRateAndPublishesProgress() throws Exception {
        LoadStatus started = service.start(config(50, 20, BALANCE_ONLY, 0, 0, 0));
        assertThat(started.state()).isEqualTo(State.RUNNING);

        LoadStatus done = await(Duration.ofSeconds(15), s -> s.state() == State.FINISHED);

        assertThat(done.totals().sent()).isCloseTo(500, within(25L));
        assertThat(done.totals().dropped()).isZero();
        assertThat(done.totals().byStatus()).containsOnlyKeys("200").containsEntry("200", done.totals().sent());
        assertThat(done.totals().p99Ms()).isNotNull();
        assertThat(done.series()).hasSizeBetween(9, 11);
        assertThat(done.series().get(5).achievedRps()).isCloseTo(50, within(15.0));
        ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
        // O estado final chega por evento: sem ele a tela ficaria "em execução".
        org.mockito.Mockito.verify(events, org.mockito.Mockito.timeout(2000).atLeast(10))
                .broadcast(eq("load.progress"), published.capture());
        Thread.sleep(200);
        verify(events, atLeast(10)).broadcast(eq("load.progress"), published.capture());
        LoadStatus last = (LoadStatus) published.getAllValues().getLast();
        assertThat(last.state()).isEqualTo(State.FINISHED);
        assertThat(last.series()).hasSizeLessThanOrEqualTo(1);
        verifyNoInteractions(agent);
    }

    @Test
    void slowGatewayNeverExceedsUsersAndStopDoesNotWaitForIt() throws Exception {
        server.stubFor(get(urlPathMatching("/api/accounts/.*")).willReturn(aResponse().withFixedDelay(8000)));
        service.start(config(100, 5, BALANCE_ONLY, 0, 0, 0));

        LoadStatus busy = await(Duration.ofSeconds(5), s -> s.series().size() >= 2);
        assertThat(busy.totals().sent()).isEqualTo(5);
        assertThat(busy.series().getLast().inFlight()).isEqualTo(5);
        assertThat(busy.totals().dropped()).isGreaterThan(100);

        service.stop();
        LoadStatus stopped = await(Duration.ofSeconds(2), s -> !s.state().live());
        assertThat(stopped.state()).isEqualTo(State.STOPPED);
        assertThat(stopped.totals().byStatus()).isEmpty();
    }

    @Test
    void concurrentStartsYieldOneRun() throws Exception {
        List<Callable<Boolean>> starts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            starts.add(() -> {
                try {
                    service.start(config(1, 2, BALANCE_ONLY, 0, 0, 0));
                    return true;
                } catch (FaultConflictException e) {
                    return false;
                }
            });
        }
        try (var pool = Executors.newFixedThreadPool(8)) {
            int accepted = 0;
            for (var result : pool.invokeAll(starts)) {
                accepted += result.get() ? 1 : 0;
            }
            assertThat(accepted).isEqualTo(1);
        }
        service.stop();
        await(Duration.ofSeconds(2), s -> s.state() == State.STOPPED);
        assertThat(service.start(config(1, 2, BALANCE_ONLY, 0, 0, 0)).state()).isEqualTo(State.RUNNING);
    }

    @Test
    void baseRulesAreInstalledWithExpiryAndRemoved() throws Exception {
        LoadStatus started = service.start(config(5, 2, new Mix(1, 1, 1, 0, 0), 200, 3, 0));

        ArgumentCaptor<EndpointRule> rules = ArgumentCaptor.forClass(EndpointRule.class);
        verify(agent, org.mockito.Mockito.times(2)).putRule(eq("account-service"), rules.capture());
        verify(agent, org.mockito.Mockito.times(2)).putRule(eq("transfer-service"), rules.capture());
        assertThat(rules.getAllValues()).allMatch(r -> r.expiresAt().equals(started.endsAt()));
        assertThat(rules.getAllValues().get(0)).satisfies(r -> {
            assertThat(r.type()).isEqualTo(RuleType.STATUS);
            assertThat(r.percent()).isEqualTo(3);
            assertThat(r.target()).isEqualTo("/accounts/*");
        });
        assertThat(rules.getAllValues().get(3).latencyMs()).isEqualTo(200);
        assertThat(rules.getAllValues()).extracting(EndpointRule::id).isSubsetOf("zz-load-1-error", "zz-load-2-latency");

        service.stop();
        await(Duration.ofSeconds(2), s -> s.state() == State.STOPPED);
        for (String s : List.of("account-service", "transfer-service")) {
            verify(agent).abortRule(s, "zz-load-1-error");
            verify(agent).abortRule(s, "zz-load-2-latency");
        }
    }

    @Test
    void businessErrorsAskForMissingAndEmptyAccounts() throws Exception {
        server.stubFor(get(urlPathMatching("/api/accounts/.*")).willReturn(aResponse().withStatus(404)));
        server.stubFor(get(urlEqualTo("/api/accounts/rica")).atPriority(1).willReturn(aResponse().withStatus(200)));
        server.stubFor(post(urlEqualTo("/api/transfers")).willReturn(aResponse().withStatus(201)));
        server.stubFor(post(urlEqualTo("/api/transfers")).atPriority(1)
                .withRequestBody(containing("\"fromAccountId\":\"vazia\"")).willReturn(aResponse().withStatus(422)));

        service.start(config(100, 10, new Mix(1, 1, 0, 0, 0), 0, 0, 50));
        LoadStatus s = await(Duration.ofSeconds(8), x -> x.totals().byStatus().size() == 4);

        assertThat(s.totals().byStatus()).containsOnlyKeys("200", "201", "404", "422");
        assertThat(s.series()).allMatch(t -> t.errorRps() == 0);
        server.verify(com.github.tomakehurst.wiremock.client.WireMock.moreThan(0),
                postRequestedFor(urlEqualTo("/api/transfers")).withRequestBody(containing("\"interbank\":false")));
    }

    @Test
    void gatewayDownFailsAndLeavesNothingRunning() {
        service = service("http://localhost:1");

        assertThatThrownBy(() -> service.start(config(1, 2, BALANCE_ONLY, 100, 0, 0)))
                .isInstanceOf(LoadStartException.class).hasMessageContaining("gateway");
        assertThat(service.status()).isEmpty();
    }

    @Test
    void stopDuringPreparationEndsStoppedAndSendsNothing() throws Exception {
        server.stubFor(post(urlEqualTo("/api/accounts")).atPriority(1)
                .willReturn(aResponse().withStatus(201).withBody("{\"id\":\"rica\"}").withFixedDelay(300)));
        Thread starter = Thread.ofVirtual().start(() -> service.start(config(50, 10, BALANCE_ONLY, 100, 0, 0)));
        while (service.status().isEmpty()) {
            Thread.sleep(5);
        }
        assertThat(service.status().orElseThrow().state()).isEqualTo(State.STARTING);

        service.stop();
        starter.join(Duration.ofSeconds(2));

        LoadStatus s = service.status().orElseThrow();
        assertThat(s.state()).isEqualTo(State.STOPPED);
        assertThat(s.totals().sent()).isZero();
    }
}

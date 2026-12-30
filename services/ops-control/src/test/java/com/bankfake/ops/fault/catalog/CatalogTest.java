package com.bankfake.ops.fault.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.Direction;
import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.adapter.PoisonPublisher;
import com.bankfake.ops.adapter.RuleType;
import com.bankfake.ops.adapter.ToxiproxyClient;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import com.bankfake.ops.fault.FaultHandler;
import com.bankfake.ops.fault.FaultParam;
import com.bankfake.ops.fault.FaultService;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

class CatalogTest {

    static final List<String> IDS = List.of("success", "http-500", "database-down", "redis-down", "kafka-down",
            "high-latency", "external-bank-timeout", "fraud-service-down", "notification-failure", "memory-leak",
            "cpu-spike", "thread-exhaustion", "retry-storm", "dlq-growth", "consumer-lag", "packet-loss",
            "network-delay", "connection-pool", "circuit-breaker-open", "deadlock", "slow-query", "redis-timeout");

    DockerGateway docker = mock(DockerGateway.class);
    ToxiproxyClient toxiproxy = mock(ToxiproxyClient.class);
    ChaosAgentClient agent = mock(ChaosAgentClient.class);
    PoisonPublisher poison = mock(PoisonPublisher.class);
    FaultService faultService = mock(FaultService.class);
    @SuppressWarnings("unchecked")
    ObjectProvider<FaultService> provider = mock(ObjectProvider.class);
    CatalogConfig config = new CatalogConfig();
    Map<String, FaultHandler> byId = new HashMap<>();

    @BeforeEach
    void setUp() {
        when(provider.getObject()).thenReturn(faultService);
        when(docker.pumbaAvailable()).thenReturn(true);
        Stream.of(
                config.successFault(provider), config.databaseDownFault(docker), config.redisDownFault(docker),
                config.kafkaDownFault(docker), config.fraudServiceDownFault(docker),
                config.externalBankTimeoutFault(toxiproxy), config.slowQueryFault(toxiproxy),
                config.redisTimeoutFault(toxiproxy), config.http500Fault(agent), config.highLatencyFault(agent),
                config.circuitBreakerOpenFault(agent), config.notificationFailureFault(agent),
                config.memoryLeakFault(agent), config.cpuSpikeFault(agent), config.threadExhaustionFault(agent),
                config.connectionPoolFault(agent), config.deadlockFault(agent), config.consumerLagFault(agent),
                config.retryStormFault(agent), config.dlqGrowthFault(poison), config.packetLossFault(docker),
                config.networkDelayFault(docker), config.customEndpointFault(agent))
                .forEach(h -> byId.put(h.descriptor().id(), h));
    }

    private Map<String, String> defaults(String id) {
        Map<String, String> p = new HashMap<>();
        for (FaultParam fp : byId.get(id).descriptor().params()) {
            p.put(fp.name(), fp.defaultValue());
        }
        return p;
    }

    private void inject(String id) {
        byId.get(id).inject(defaults(id));
    }

    private void revert(String id) {
        byId.get(id).revert(defaults(id));
    }

    private EndpointRule capturedRule(String service) {
        ArgumentCaptor<EndpointRule> rule = ArgumentCaptor.forClass(EndpointRule.class);
        verify(agent).putRule(eq(service), rule.capture());
        return rule.getValue();
    }

    @Test
    void has22FaultsWithUniqueIdsInPortuguese() {
        List<FaultDescriptor> listed = byId.values().stream().filter(FaultHandler::listedInCatalog)
                .map(FaultHandler::descriptor).toList();
        assertThat(listed).hasSize(22);
        assertThat(listed.stream().map(FaultDescriptor::id)).containsExactlyInAnyOrderElementsOf(IDS);
        assertThat(listed).allSatisfy(d -> {
            assertThat(d.name()).isNotBlank();
            assertThat(d.description()).isNotBlank();
            assertThat(d.available()).isTrue();
        });
        assertThat(listed.stream().map(FaultDescriptor::name)).doesNotHaveDuplicates();
        assertThat(byId.get("custom-endpoint").listedInCatalog()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"success,lite", "http-500,lite", "database-down,lite", "redis-down,lite", "kafka-down,full",
            "high-latency,lite", "external-bank-timeout,full", "fraud-service-down,full",
            "notification-failure,full", "memory-leak,lite", "cpu-spike,lite", "thread-exhaustion,lite",
            "retry-storm,full", "dlq-growth,full", "consumer-lag,full", "packet-loss,full", "network-delay,full",
            "connection-pool,lite", "circuit-breaker-open,full", "deadlock,lite", "slow-query,lite",
            "redis-timeout,lite"})
    void minProfileMatchesTable(String id, String profile) {
        assertThat(byId.get(id).descriptor().minProfile()).isEqualTo(Profile.valueOf(profile));
    }

    @ParameterizedTest
    @CsvSource({"database-down,postgres", "redis-down,redis", "kafka-down,kafka", "fraud-service-down,fraud-service"})
    void containerFaultsStopAndStartTheService(String id, String service) {
        inject(id);
        verify(docker).stop(service);
        revert(id);
        verify(docker).start(service);
    }

    @Test
    void databaseDownStopsPostgres() {
        inject("database-down");
        verify(docker).stop("postgres");
    }

    @Test
    void slowQueryAdds800msLatencyToxicOnPostgres() {
        inject("slow-query");
        verify(toxiproxy).addToxic("postgres", "slow-query", "latency", Map.of("latency", 800L));
        revert("slow-query");
        verify(toxiproxy).removeToxic("postgres", "slow-query");
    }

    @Test
    void redisTimeoutAdds1500msTimeoutToxicOnRedis() {
        inject("redis-timeout");
        verify(toxiproxy).addToxic("redis", "redis-timeout", "timeout", Map.of("timeout", 1500L));
        revert("redis-timeout");
        verify(toxiproxy).removeToxic("redis", "redis-timeout");
    }

    @Test
    void externalBankTimeoutHoldsTheConnection() {
        inject("external-bank-timeout");
        verify(toxiproxy).addToxic("external-bank", "external-bank-timeout", "timeout", Map.of("timeout", 0));
        revert("external-bank-timeout");
        verify(toxiproxy).removeToxic("external-bank", "external-bank-timeout");
    }

    @Test
    void http500PutsInboundStatusRuleOnTransferPosts() {
        inject("http-500");
        EndpointRule rule = capturedRule("transfer-service");
        assertThat(rule).isEqualTo(new EndpointRule("catalog-http-500", Direction.INBOUND, "POST", "/transfers",
                RuleType.STATUS, 30, 500, 0, 0, null));
        revert("http-500");
        verify(agent).deleteRule("transfer-service", "catalog-http-500");
    }

    @Test
    void highLatencyPutsInboundLatencyRuleOnAccountGets() {
        inject("high-latency");
        assertThat(capturedRule("account-service")).isEqualTo(new EndpointRule("catalog-high-latency",
                Direction.INBOUND, "GET", "/accounts/*", RuleType.LATENCY, 100, 0, 1500, 300, null));
        revert("high-latency");
        verify(agent).deleteRule("account-service", "catalog-high-latency");
    }

    @Test
    void circuitBreakerOpenPutsOutbound503OnFraudWithoutTouchingRetry() {
        inject("circuit-breaker-open");
        assertThat(capturedRule("transfer-service")).isEqualTo(new EndpointRule("catalog-circuit-breaker-open",
                Direction.OUTBOUND, null, "fraud", RuleType.STATUS, 100, 503, 0, 0, null));
        revert("circuit-breaker-open");
        verify(agent).deleteRule("transfer-service", "catalog-circuit-breaker-open");
        org.mockito.Mockito.verify(agent, org.mockito.Mockito.never()).startJvm(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({
            "notification-failure,notification-service,consumer-failure",
            "memory-leak,account-service,memory-leak",
            "cpu-spike,transfer-service,cpu-spike",
            "thread-exhaustion,account-service,thread-exhaustion",
            "connection-pool,account-service,connection-pool",
            "deadlock,account-service,deadlock",
            "consumer-lag,statement-service,consumer-lag"})
    void jvmFaultsStartAndStopTheKind(String id, String service, String kind) {
        inject(id);
        verify(agent).startJvm(eq(service), eq(kind), any());
        revert(id);
        verify(agent).stopJvm(service, kind);
    }

    @Test
    void jvmDefaultsFollowTheTable() {
        assertThat(defaults("memory-leak")).containsEntry("chunkMb", "1").containsEntry("intervalMs", "200");
        assertThat(defaults("cpu-spike")).containsEntry("threads", "auto");
        assertThat(defaults("thread-exhaustion")).containsEntry("sleepMs", "5000");
        assertThat(defaults("consumer-lag")).containsEntry("delayMs", "2000");
        assertThat(defaults("connection-pool")).containsEntry("holdSeconds", "120");
        assertThat(defaults("dlq-growth")).containsEntry("count", "50");
        assertThat(defaults("packet-loss")).containsEntry("percent", "30");
        assertThat(defaults("network-delay")).containsEntry("timeMs", "500").containsEntry("jitterMs", "100");
    }

    @Test
    void jvmFaultRejectsNonNumericParamsWith400BeforeAnythingIsRecorded() {
        org.junit.jupiter.api.Assertions.assertThrows(com.bankfake.ops.fault.FaultInvalidParamException.class,
                () -> byId.get("memory-leak").validate(Map.of("chunkMb", "abc")));
        org.junit.jupiter.api.Assertions.assertThrows(com.bankfake.ops.fault.FaultInvalidParamException.class,
                () -> byId.get("cpu-spike").validate(Map.of("threads", "muitas")));
        // valores válidos: inteiros, e "auto" onde o padrão não é numérico
        byId.get("memory-leak").validate(Map.of("chunkMb", "4", "intervalMs", "100"));
        byId.get("cpu-spike").validate(Map.of("threads", "auto"));
        byId.get("cpu-spike").validate(Map.of("threads", "3"));
    }

    @Test
    void jvmFaultForwardsOnlyDeclaredParams() {
        byId.get("cpu-spike").inject(Map.of("threads", "4", "lixo", "x"));
        verify(agent).startJvm("transfer-service", "cpu-spike", Map.of("threads", "4"));
    }

    @Test
    void retryStormPutsOutboundRuleAndStartsKind() {
        inject("retry-storm");
        InOrder order = inOrder(agent);
        order.verify(agent).putRule("transfer-service", new EndpointRule("catalog-retry-storm", Direction.OUTBOUND,
                null, "fraud", RuleType.STATUS, 100, 503, 0, 0, null));
        order.verify(agent).startJvm("transfer-service", "retry-storm", Map.of());
    }

    @Test
    void retryStormRevertStopsKindAndRemovesRuleEvenIfFirstStepFails() {
        org.mockito.Mockito.doThrow(new com.bankfake.ops.adapter.AdapterException("x"))
                .when(agent).stopJvm("transfer-service", "retry-storm");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> revert("retry-storm"))
                .isInstanceOf(com.bankfake.ops.adapter.AdapterException.class);
        verify(agent).deleteRule("transfer-service", "catalog-retry-storm");
    }

    @Test
    void circuitBreakerAndRetryStormConflict() {
        Set<String> breaker = byId.get("circuit-breaker-open").conflictKeys(defaults("circuit-breaker-open"));
        Set<String> storm = byId.get("retry-storm").conflictKeys(defaults("retry-storm"));
        assertThat(breaker).contains("outbound:transfer-service:fraud");
        assertThat(storm).contains("outbound:transfer-service:fraud");
    }

    @Test
    void unrelatedFaultsDoNotConflict() {
        Set<String> http500 = byId.get("http-500").conflictKeys(defaults("http-500"));
        Set<String> latency = byId.get("high-latency").conflictKeys(defaults("high-latency"));
        Set<String> db = byId.get("database-down").conflictKeys(Map.of());
        Set<String> slow = byId.get("slow-query").conflictKeys(defaults("slow-query"));
        assertThat(http500).doesNotContainAnyElementsOf(latency).doesNotContainAnyElementsOf(db);
        assertThat(db).doesNotContainAnyElementsOf(slow);
    }

    @Test
    void customEndpointConflictsWithCatalogRuleOnSameTarget() {
        EndpointRule onTransfers = new EndpointRule("r1", Direction.INBOUND, null, "/transfers", RuleType.LATENCY,
                100, 0, 100, 0, null);
        Set<String> custom = byId.get("custom-endpoint").conflictKeys(
                CustomEndpointFault.toParams("transfer-service", onTransfers));
        assertThat(custom).contains("rule:transfer-service:inbound:/transfers");
        assertThat(byId.get("http-500").conflictKeys(defaults("http-500"))).containsAnyElementsOf(custom);

        EndpointRule onFraud = new EndpointRule("r2", Direction.OUTBOUND, null, "fraud", RuleType.STATUS, 50, 503,
                0, 0, null);
        assertThat(byId.get("circuit-breaker-open").conflictKeys(Map.of()))
                .containsAnyElementsOf(byId.get("custom-endpoint").conflictKeys(
                        CustomEndpointFault.toParams("transfer-service", onFraud)));
    }

    @Test
    void customEndpointRoundTripsTheRuleThroughParams() {
        EndpointRule rule = new EndpointRule("r3", Direction.INBOUND, "GET", "/accounts/*", RuleType.STATUS, 40,
                503, 0, 0, java.time.Instant.parse("2026-12-13T10:00:00Z"));
        Map<String, String> params = CustomEndpointFault.toParams("account-service", rule);
        byId.get("custom-endpoint").inject(params);
        verify(agent).putRule("account-service", rule);
        byId.get("custom-endpoint").revert(params);
        verify(agent).deleteRule("account-service", "r3");
    }

    @Test
    void dlqGrowthPublishesCountPoisonMessages() {
        inject("dlq-growth");
        verify(poison).publish(50);
        revert("dlq-growth");
        verifyNoInteractions(toxiproxy, agent);
        org.mockito.Mockito.verify(docker, org.mockito.Mockito.never()).stop(any());
    }

    @Test
    void successTriggersCorrectAll() {
        inject("success");
        verify(faultService).correctAll();
    }

    @Test
    void packetLossRunsNetemLossPumbaOnTransferService() {
        when(docker.containerName("transfer-service")).thenReturn("bankfake-transfer-service-1");
        when(docker.netemLossArgs(any(), eq(30), eq("bankfake-transfer-service-1")))
                .thenReturn(List.of("netem", "loss"));
        when(docker.runPumba(anyList(), any(Duration.class), eq("transfer-service"))).thenReturn("pumba-1");
        inject("packet-loss");
        verify(docker).netemLossArgs(Duration.ofMinutes(10), 30, "bankfake-transfer-service-1");
        verify(docker).runPumba(List.of("netem", "loss"), Duration.ofMinutes(10), "transfer-service");
    }

    @Test
    void pumbaUsesFaultDurationWhenGiven() {
        when(docker.containerName("transfer-service")).thenReturn("c1");
        when(docker.netemLossArgs(any(), eq(30), eq("c1"))).thenReturn(List.of("netem", "loss"));
        Map<String, String> params = new java.util.HashMap<>(defaults("packet-loss"));
        params.put("_durationSeconds", "90");
        byId.get("packet-loss").inject(params);
        verify(docker).netemLossArgs(Duration.ofSeconds(90), 30, "c1");
        verify(docker).runPumba(List.of("netem", "loss"), Duration.ofSeconds(90), "transfer-service");
    }

    @Test
    void dlqGrowthRejectsCountOutOfRange() {
        for (String bad : List.of("0", "1001", "-3", "abc", "")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> byId.get("dlq-growth").validate(Map.of("count", bad)))
                    .isInstanceOf(com.bankfake.ops.fault.FaultInvalidParamException.class);
        }
        byId.get("dlq-growth").validate(Map.of("count", "1000"));
    }

    @Test
    void networkDelayRunsNetemDelayPumbaOnTransferService() {
        when(docker.containerName("transfer-service")).thenReturn("c1");
        inject("network-delay");
        verify(docker).netemDelayArgs(Duration.ofMinutes(10), 500, 100, "c1");
    }

    @Test
    void packetLossRevertRemovesPumbaContainer() {
        when(docker.containerName("transfer-service")).thenReturn("c1");
        when(docker.runPumba(anyList(), any(Duration.class), eq("transfer-service"))).thenReturn("pumba-1");
        inject("packet-loss");
        revert("packet-loss");
        var order = org.mockito.Mockito.inOrder(docker);
        order.verify(docker).removePumba("pumba-1");
        order.verify(docker).removePumbaTargeting("transfer-service");
        order.verify(docker).clearNetem("transfer-service");
    }

    @Test
    void pumbaRevertFailsWhenTheNetworkRuleSurvives() {
        org.mockito.Mockito.doThrow(new com.bankfake.ops.adapter.AdapterException("não foi desfeita"))
                .when(docker).clearNetem("transfer-service");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> revert("packet-loss"))
                .isInstanceOf(com.bankfake.ops.adapter.AdapterException.class);
    }

    @Test
    void onlyNetworkRuleFaultsExpireByDefault() {
        assertThat(byId.values()).filteredOn(h -> h.defaultDuration().isPresent())
                .extracting(h -> h.descriptor().id())
                .containsExactlyInAnyOrder("packet-loss", "network-delay");
    }

    @Test
    void pumbaRevertWithoutMemoryFallsBackToLabelSweep() {
        revert("packet-loss");
        verify(docker, org.mockito.Mockito.never()).removePumba(any());
        verify(docker).removePumbaTargeting("transfer-service");
    }

    @Test
    void packetLossAndNetworkDelayConflict() {
        assertThat(byId.get("packet-loss").conflictKeys(Map.of()))
                .containsAnyElementsOf(byId.get("network-delay").conflictKeys(Map.of()));
    }

    @Test
    void pumbaFaultsReflectPumbaAvailabilityAtRequestTime() {
        assertThat(byId.get("packet-loss").descriptor().available()).isTrue();
        when(docker.pumbaAvailable()).thenReturn(false);
        when(docker.pumbaUnavailableReason()).thenReturn("o Pumba não pôde rodar: sem socket");
        FaultDescriptor d = byId.get("network-delay").descriptor();
        assertThat(d.available()).isFalse();
        assertThat(d.unavailableReason()).isEqualTo("o Pumba não pôde rodar: sem socket");
    }
}

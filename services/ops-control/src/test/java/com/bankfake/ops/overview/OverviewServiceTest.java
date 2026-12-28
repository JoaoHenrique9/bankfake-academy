package com.bankfake.ops.overview;

import static com.bankfake.ops.overview.OverviewService.ERROR_RPS_QUERY;
import static com.bankfake.ops.overview.OverviewService.P99_QUERY;
import static com.bankfake.ops.overview.OverviewService.RPS_QUERY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bankfake.ops.adapter.AdapterException;
import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.DockerGateway.ContainerStatus;
import com.bankfake.ops.adapter.DockerGateway.ContainerUsage;
import com.bankfake.ops.fault.FaultService;
import com.bankfake.ops.fault.ProfileGuard;
import com.bankfake.ops.overview.Overview.Component;
import com.bankfake.ops.overview.Overview.Status;
import com.bankfake.ops.recovery.PrometheusClient;
import com.bankfake.ops.recovery.PrometheusClient.PromAlert;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OverviewServiceTest {

    static final List<String> LITE = List.of("postgres", "redis", "toxiproxy", "account-service",
            "transfer-service", "api-gateway");
    static final List<String> FULL = List.of("postgres", "redis", "toxiproxy", "account-service",
            "transfer-service", "api-gateway", "kafka", "fraud-service", "statement-service", "notification-service");

    DockerGateway docker = mock(DockerGateway.class);
    PrometheusClient prometheus = mock(PrometheusClient.class);
    ContainerStatsCache stats = mock(ContainerStatsCache.class);
    FaultService faults = mock(FaultService.class);
    Map<String, ContainerStatus> containers = new HashMap<>();

    @BeforeEach
    void healthy() {
        FULL.forEach(s -> containers.put(s, new ContainerStatus("id-" + s, "running", "healthy")));
        when(docker.projectContainers()).thenReturn(containers);
        when(stats.get(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(prometheus.byService(RPS_QUERY)).thenReturn(Map.of("account-service", 10.0));
    }

    private Overview snapshot(String profile) {
        return new OverviewService(docker, prometheus, stats, faults, new ProfileGuard(profile, LITE, FULL),
                Clock.systemUTC()).snapshot();
    }

    private static Component find(Overview o, String id) {
        return o.components().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    private static PromAlert alert(String name, String state, Map<String, String> extra) {
        Map<String, String> labels = new HashMap<>(extra);
        labels.put("alertname", name);
        labels.put("familia", "causa");
        return new PromAlert(labels, name, state, Instant.EPOCH);
    }

    @Test
    void healthyStackIsAllUp() {
        when(stats.get("id-redis")).thenReturn(Optional.of(new ContainerUsage(1.5, 12, 64)));

        Overview o = snapshot("full");

        assertThat(o.components()).extracting(Component::id).containsExactly("api-gateway", "account-service",
                "transfer-service", "fraud-service", "statement-service", "notification-service", "kafka",
                "postgres", "redis");
        assertThat(o.components()).allMatch(c -> c.status() == Status.UP && c.reasons().isEmpty());
        assertThat(find(o, "account-service").errorRatio()).isZero();
        assertThat(find(o, "transfer-service").errorRatio()).isNull();
        assertThat(find(o, "redis").memoryMb()).isEqualTo(12);
        assertThat(o.prometheusAvailable()).isTrue();
        assertThat(o.dockerAvailable()).isTrue();
    }

    @Test
    void stoppedContainerIsDown() {
        containers.put("redis", new ContainerStatus("r", "exited", null));
        containers.put("kafka", new ContainerStatus("k", "running", "unhealthy"));
        containers.remove("postgres");

        Overview o = snapshot("full");

        assertThat(find(o, "redis").status()).isEqualTo(Status.DOWN);
        assertThat(find(o, "redis").reasons()).containsExactly("container parado (exited)");
        assertThat(find(o, "kafka").reasons()).containsExactly("healthcheck falhando");
        assertThat(find(o, "postgres").reasons()).containsExactly("container não encontrado");
    }

    @Test
    void highErrorRatioDegrades() {
        when(prometheus.byService(ERROR_RPS_QUERY)).thenReturn(Map.of("account-service", 3.0));

        Component account = find(snapshot("full"), "account-service");

        assertThat(account.status()).isEqualTo(Status.DEGRADED);
        assertThat(account.reasons()).containsExactly("30,0% de erros 5xx");
        assertThat(account.errorRatio()).isEqualTo(0.3);
    }

    @Test
    void slowP99Degrades() {
        when(prometheus.byService(P99_QUERY)).thenReturn(Map.of("account-service", 1800.0, "fraud-service", 900.0));

        Overview o = snapshot("full");

        assertThat(find(o, "account-service").reasons()).containsExactly("p99 de 1,8 s");
        assertThat(find(o, "fraud-service").status()).isEqualTo(Status.UP);
    }

    @Test
    void firingAlertDegradesItsComponentAndPendingDoesNot() {
        when(prometheus.alerts()).thenReturn(List.of(
                alert("CPUAlta", "pending", Map.of("service", "account-service")),
                alert("ServicoForaDoAr", "firing", Map.of("job", "transfer-service")),
                alert("NotificacoesAtrasadas", "firing", Map.of())));

        Overview o = snapshot("full");

        assertThat(find(o, "account-service").status()).isEqualTo(Status.UP);
        assertThat(find(o, "transfer-service").status()).isEqualTo(Status.DEGRADED);
        assertThat(find(o, "transfer-service").reasons()).containsExactly("alerta ServicoForaDoAr");
        assertThat(o.alerts()).extracting(Overview.Alert::state).containsExactly("firing", "firing", "pending");
        assertThat(o.alerts()).filteredOn(a -> a.name().equals("NotificacoesAtrasadas"))
                .singleElement().satisfies(a -> assertThat(a.component()).isNull());
    }

    @Test
    void liteBlocksFullOnlyComponentsAndHidesTheirAlerts() {
        LITE.forEach(s -> containers.put(s, new ContainerStatus("id-" + s, "running", "healthy")));
        List.of("kafka", "fraud-service", "statement-service", "notification-service").forEach(containers::remove);
        when(prometheus.alerts()).thenReturn(List.of(
                alert("ServicoOpcionalForaDoAr", "firing", Map.of("job", "fraud-service", "perfil", "full"))));

        Overview o = snapshot("lite");

        assertThat(o.components()).filteredOn(c -> c.status() == Status.BLOCKED).extracting(Component::id)
                .containsExactly("fraud-service", "statement-service", "notification-service", "kafka");
        assertThat(find(o, "kafka").reasons()).containsExactly("requer perfil completo");
        assertThat(o.alerts()).isEmpty();
    }

    @Test
    void prometheusDownStillReportsContainers() {
        when(prometheus.byService(RPS_QUERY)).thenThrow(new IllegalStateException("fora"));
        containers.put("redis", new ContainerStatus("r", "exited", null));

        Overview o = snapshot("full");

        assertThat(o.prometheusAvailable()).isFalse();
        assertThat(o.alerts()).isEmpty();
        assertThat(find(o, "redis").status()).isEqualTo(Status.DOWN);
        assertThat(find(o, "account-service").status()).isEqualTo(Status.UP);
        assertThat(find(o, "account-service").rps()).isNull();
    }

    @Test
    void dockerDownIsUnknownNotError() {
        when(docker.projectContainers()).thenThrow(new AdapterException("sem socket"));

        Overview o = snapshot("full");

        assertThat(o.dockerAvailable()).isFalse();
        assertThat(o.components()).allMatch(c -> c.status() == Status.UNKNOWN);
        assertThat(find(o, "account-service").rps()).isEqualTo(10.0);
    }
}

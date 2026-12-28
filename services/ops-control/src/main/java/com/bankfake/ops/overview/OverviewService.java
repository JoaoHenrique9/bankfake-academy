package com.bankfake.ops.overview;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.DockerGateway.ContainerStatus;
import com.bankfake.ops.adapter.DockerGateway.ContainerUsage;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import com.bankfake.ops.fault.FaultService;
import com.bankfake.ops.fault.ProfileGuard;
import com.bankfake.ops.overview.Overview.Alert;
import com.bankfake.ops.overview.Overview.Component;
import com.bankfake.ops.overview.Overview.Status;
import com.bankfake.ops.recovery.PrometheusClient;
import com.bankfake.ops.recovery.PrometheusClient.PromAlert;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Junta containers (Docker), tráfego e alertas (Prometheus) e falhas ativas numa foto. Uma fonte fora do ar tira só
 * os dados dela: o Mission Control precisa funcionar justamente quando algo está quebrado.
 */
@Service
public class OverviewService {

    private static final Logger log = LoggerFactory.getLogger(OverviewService.class);

    static final double MAX_ERROR_RATIO = 0.05;
    static final double MAX_P99_MS = 1000;

    /** Só tráfego de negócio: o scrape do Prometheus e os healthchecks batem no actuator o tempo todo. */
    private static final String BUSINESS = "uri!~\"/actuator.*|/chaos.*\"";
    static final String RPS_QUERY =
            "sum by (service) (rate(http_server_requests_seconds_count{" + BUSINESS + "}[1m]))";
    static final String ERROR_RPS_QUERY =
            "sum by (service) (rate(http_server_requests_seconds_count{" + BUSINESS + ",status=~\"5..\"}[1m]))";
    static final String P99_QUERY = "1000 * histogram_quantile(0.99, sum by (le, service) "
            + "(rate(http_server_requests_seconds_bucket{" + BUSINESS + "}[1m])))";

    private static final Map<String, String> COMPONENTS = new LinkedHashMap<>();

    static {
        COMPONENTS.put("api-gateway", "Gateway");
        COMPONENTS.put("account-service", "Account");
        COMPONENTS.put("transfer-service", "Transfer");
        COMPONENTS.put("fraud-service", "Fraud");
        COMPONENTS.put("statement-service", "Statement");
        COMPONENTS.put("notification-service", "Notification");
        COMPONENTS.put("kafka", "Kafka");
        COMPONENTS.put("postgres", "PostgreSQL");
        COMPONENTS.put("redis", "Redis");
    }

    private final DockerGateway docker;
    private final PrometheusClient prometheus;
    private final ContainerStatsCache stats;
    private final FaultService faults;
    private final ProfileGuard profile;
    private final Clock clock;

    public OverviewService(DockerGateway docker, PrometheusClient prometheus, ContainerStatsCache stats,
                           FaultService faults, ProfileGuard profile, Clock clock) {
        this.docker = docker;
        this.prometheus = prometheus;
        this.stats = stats;
        this.faults = faults;
        this.profile = profile;
        this.clock = clock;
    }

    private record Metrics(Map<String, Double> rps, Map<String, Double> errorRps, Map<String, Double> p99Ms,
                           List<Alert> alerts) {
        static final Metrics NONE = new Metrics(Map.of(), Map.of(), Map.of(), List.of());
    }

    public Overview snapshot() {
        Optional<Map<String, ContainerStatus>> containers = readContainers();
        Optional<Metrics> read = readMetrics();
        Metrics metrics = read.orElse(Metrics.NONE);
        List<Component> components = COMPONENTS.entrySet().stream()
                .map(e -> component(e.getKey(), e.getValue(), containers, metrics))
                .toList();
        return new Overview(profile.profile().name(), clock.instant(), read.isPresent(), containers.isPresent(),
                components, metrics.alerts(), faults.active());
    }

    private Optional<Map<String, ContainerStatus>> readContainers() {
        try {
            Map<String, ContainerStatus> containers = docker.projectContainers();
            stats.refreshIfStale(COMPONENTS.keySet().stream().map(containers::get)
                    .filter(c -> c != null && "running".equals(c.state()))
                    .map(ContainerStatus::id).toList());
            return Optional.of(containers);
        } catch (RuntimeException e) {
            log.warn("Mission Control sem dados do Docker: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** Para na primeira falha: com o Prometheus travado, cada consulta a mais custaria outro timeout. */
    private Optional<Metrics> readMetrics() {
        try {
            return Optional.of(new Metrics(prometheus.byService(RPS_QUERY), prometheus.byService(ERROR_RPS_QUERY),
                    prometheus.byService(P99_QUERY), readAlerts()));
        } catch (RuntimeException e) {
            log.warn("Mission Control sem dados do Prometheus: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private List<Alert> readAlerts() {
        boolean lite = profile.profile() == Profile.lite;
        return prometheus.alerts().stream()
                .filter(a -> !(lite && "full".equals(a.labels().get("perfil"))))
                .map(OverviewService::toAlert)
                .sorted(Comparator.comparing((Alert a) -> !"firing".equals(a.state()))
                        .thenComparing(Alert::activeAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Alert::name))
                .toList();
    }

    private static Alert toAlert(PromAlert a) {
        Map<String, String> labels = a.labels();
        String component = List.of("service", "job", "consumergroup").stream()
                .map(labels::get).filter(COMPONENTS::containsKey).findFirst().orElse(null);
        return new Alert(labels.getOrDefault("alertname", "?"), labels.get("familia"), labels.get("severity"),
                a.state(), component, a.summary(), a.activeAt());
    }

    private Component component(String id, String name, Optional<Map<String, ContainerStatus>> containers,
                                Metrics metrics) {
        if (!profile.runs(id)) {
            return new Component(id, name, Status.BLOCKED, List.of(ProfileGuard.REQUIRES_FULL),
                    null, null, null, null, null, null);
        }
        Double rps = metrics.rps().get(id);
        Double errorRatio = rps == null || rps <= 0 ? null : metrics.errorRps().getOrDefault(id, 0.0) / rps;
        Double p99 = metrics.p99Ms().get(id);
        ContainerStatus container = containers.map(m -> m.get(id)).orElse(null);
        ContainerUsage usage = container == null || !"running".equals(container.state())
                ? null : stats.get(container.id()).orElse(null);

        List<String> down = containers.isPresent() ? downReasons(container) : List.of();
        List<String> degraded = degradedReasons(id, container, errorRatio, p99, metrics.alerts());
        Status status = !down.isEmpty() ? Status.DOWN
                : containers.isEmpty() ? Status.UNKNOWN
                : !degraded.isEmpty() ? Status.DEGRADED : Status.UP;
        List<String> reasons = new ArrayList<>(down);
        if (status == Status.UNKNOWN) {
            reasons.add("sem resposta do Docker");
        }
        reasons.addAll(degraded);
        return new Component(id, name, status, List.copyOf(reasons),
                usage == null ? null : usage.cpuPercent(),
                usage == null ? null : usage.memoryMb(),
                usage == null ? null : usage.memoryLimitMb(),
                rps, errorRatio, p99);
    }

    private static List<String> downReasons(ContainerStatus container) {
        if (container == null) {
            return List.of("container não encontrado");
        }
        if (!"running".equals(container.state())) {
            return List.of("container parado (" + container.state() + ")");
        }
        return "unhealthy".equals(container.health()) ? List.of("healthcheck falhando") : List.of();
    }

    private static List<String> degradedReasons(String id, ContainerStatus container, Double errorRatio, Double p99,
                                                List<Alert> alerts) {
        List<String> reasons = new ArrayList<>();
        if (container != null && "starting".equals(container.health())) {
            reasons.add("iniciando");
        }
        if (errorRatio != null && errorRatio > MAX_ERROR_RATIO) {
            reasons.add(String.format(Locale.of("pt", "BR"), "%.1f%% de erros 5xx", errorRatio * 100));
        }
        if (p99 != null && p99 > MAX_P99_MS) {
            reasons.add(String.format(Locale.of("pt", "BR"), "p99 de %.1f s", p99 / 1000));
        }
        alerts.stream().filter(a -> id.equals(a.component()) && "firing".equals(a.state()))
                .map(a -> "alerta " + a.name()).distinct().forEach(reasons::add);
        return reasons;
    }
}

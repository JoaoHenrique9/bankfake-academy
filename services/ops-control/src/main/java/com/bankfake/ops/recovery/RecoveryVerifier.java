package com.bankfake.ops.recovery;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.fault.ActiveFault;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Espera a recuperação medida: {@code consecutive} leituras verdes seguidas, a cada {@code interval}, com
 * containers do perfil saudáveis, razão de 5xx abaixo de 1% (ou sem tráfego) e nenhum alerta {@code firing}
 * de {@code familia="causa"}. Sem sucesso até {@code timeout}, devolve {@code ok=false}.
 */
@Component
public class RecoveryVerifier {

    private static final Logger log = LoggerFactory.getLogger(RecoveryVerifier.class);
    static final double MAX_ERROR_RATIO = 0.01;

    private final DockerGateway docker;
    private final PrometheusClient prometheus;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Set<String> services;
    private final boolean lite;
    private final Duration timeout;
    private final Duration interval;
    private final int consecutive;

    public RecoveryVerifier(DockerGateway docker, PrometheusClient prometheus, Clock clock, Sleeper sleeper,
                            @Value("${bankfake.profile:full}") String profile,
                            @Value("${ops.profile-services.lite}") List<String> lite,
                            @Value("${ops.profile-services.full}") List<String> full,
                            @Value("${ops.recovery.timeout-seconds:180}") long timeoutSeconds,
                            @Value("${ops.recovery.interval-seconds:5}") long intervalSeconds,
                            @Value("${ops.recovery.consecutive:3}") int consecutive) {
        this.docker = docker;
        this.prometheus = prometheus;
        this.clock = clock;
        this.sleeper = sleeper;
        this.lite = "lite".equalsIgnoreCase(profile.trim());
        this.services = new LinkedHashSet<>(this.lite ? lite : full);
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.interval = Duration.ofSeconds(intervalSeconds);
        this.consecutive = consecutive;
    }

    public RecoveryResult await(ActiveFault fault) {
        return await(fault, timeout, interval, consecutive, checks -> { });
    }

    public RecoveryResult await(ActiveFault fault, Consumer<List<RecoveryCheck>> onReading) {
        return await(fault, timeout, interval, consecutive, onReading);
    }

    public RecoveryResult await(ActiveFault fault, Duration timeout, Duration interval, int consecutive) {
        return await(fault, timeout, interval, consecutive, checks -> { });
    }

    /** @param onReading chamado a cada leitura com as verificações dela (o progresso mostrado na UI) */
    public RecoveryResult await(ActiveFault fault, Duration timeout, Duration interval, int consecutive,
                                Consumer<List<RecoveryCheck>> onReading) {
        Instant deadline = clock.instant().plus(timeout);
        int streak = 0;
        List<RecoveryCheck> last = List.of();
        while (true) {
            last = read();
            streak = last.stream().allMatch(RecoveryCheck::ok) ? streak + 1 : 0;
            onReading.accept(last);
            if (streak >= consecutive) {
                return new RecoveryResult(true, last);
            }
            if (!clock.instant().isBefore(deadline)) {
                log.warn("Recuperação de {} ({}) não confirmada em {}s", fault.faultId(), fault.id(),
                        timeout.toSeconds());
                return new RecoveryResult(false, last);
            }
            try {
                sleeper.sleep(interval);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new RecoveryResult(false, last);
            }
        }
    }

    private List<RecoveryCheck> read() {
        List<RecoveryCheck> checks = new ArrayList<>(3);
        checks.add(containers());
        checks.add(errorRate());
        checks.add(causeAlerts());
        return List.copyOf(checks);
    }

    private RecoveryCheck containers() {
        try {
            List<String> unhealthy = services.stream().filter(s -> !docker.isHealthy(s)).toList();
            return unhealthy.isEmpty()
                    ? new RecoveryCheck("containers", true, services.size() + "/" + services.size() + " saudáveis")
                    : new RecoveryCheck("containers", false, "não saudáveis: " + String.join(", ", unhealthy));
        } catch (RuntimeException e) {
            return new RecoveryCheck("containers", false, "erro: " + e.getMessage());
        }
    }

    private RecoveryCheck errorRate() {
        try {
            OptionalDouble ratio = prometheus.errorRatio();
            if (ratio.isEmpty()) {
                return new RecoveryCheck("error_rate", true, "sem tráfego");
            }
            return new RecoveryCheck("error_rate", ratio.getAsDouble() < MAX_ERROR_RATIO,
                    String.format(java.util.Locale.ROOT, "%.4f", ratio.getAsDouble()));
        } catch (RuntimeException e) {
            return new RecoveryCheck("error_rate", false, "erro: " + e.getMessage());
        }
    }

    private RecoveryCheck causeAlerts() {
        try {
            List<String> firing = prometheus.firingCauseAlerts(lite);
            return firing.isEmpty() ? new RecoveryCheck("cause_alerts", true, "nenhum")
                    : new RecoveryCheck("cause_alerts", false, String.join(", ", firing));
        } catch (RuntimeException e) {
            return new RecoveryCheck("cause_alerts", false, "erro: " + e.getMessage());
        }
    }
}

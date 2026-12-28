package com.bankfake.ops.overview;

import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.DockerGateway.ContainerUsage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Último uso conhecido de CPU e memória por container. Cada leitura do Docker leva de 1 a 2 s, então quem pede
 * recebe o valor guardado e, se ele envelheceu, dispara a próxima leitura em segundo plano. Sem ninguém olhando,
 * não há leitura nenhuma.
 */
@Component
public class ContainerStatsCache {

    private static final Logger log = LoggerFactory.getLogger(ContainerStatsCache.class);
    static final Duration MAX_AGE = Duration.ofSeconds(5);

    private final DockerGateway docker;
    private final Clock clock;
    private final Map<String, ContainerUsage> usage = new ConcurrentHashMap<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Instant refreshedAt = Instant.EPOCH;

    public ContainerStatsCache(DockerGateway docker, Clock clock) {
        this.docker = docker;
        this.clock = clock;
    }

    public Optional<ContainerUsage> get(String containerId) {
        return Optional.ofNullable(usage.get(containerId));
    }

    /** Agenda uma leitura dos containers em execução se a última tem mais de {@link #MAX_AGE}. Não bloqueia. */
    public void refreshIfStale(Collection<String> runningIds) {
        if (Duration.between(refreshedAt, clock.instant()).compareTo(MAX_AGE) < 0
                || !refreshing.compareAndSet(false, true)) {
            return;
        }
        List<String> ids = List.copyOf(runningIds);
        Thread.ofVirtual().name("container-stats").start(() -> {
            try {
                refresh(ids);
            } finally {
                refreshedAt = clock.instant();
                refreshing.set(false);
            }
        });
    }

    void refresh(List<String> ids) {
        usage.keySet().retainAll(Set.copyOf(ids));
        // Threads de plataforma: o transporte do docker-java usa blocos synchronized, que prenderiam carrier threads.
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            ids.forEach(id -> pool.submit(() -> {
                try {
                    docker.usage(id).ifPresentOrElse(u -> usage.put(id, u), () -> usage.remove(id));
                } catch (RuntimeException e) {
                    usage.remove(id);
                    log.debug("Uso do container {} indisponível: {}", id, e.getMessage());
                }
            }));
        }
    }
}

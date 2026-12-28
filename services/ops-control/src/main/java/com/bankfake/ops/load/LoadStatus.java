package com.bankfake.ops.load;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Estado de uma carga. No evento SSE {@code load.progress}, {@code series} traz só o último ponto. */
public record LoadStatus(
        String id,
        State state,
        LoadConfig config,
        Instant startedAt,
        Instant endsAt,
        Totals totals,
        List<Tick> series) {

    public enum State {
        STARTING, RUNNING, FINISHED, STOPPED;

        public boolean live() {
            return this == STARTING || this == RUNNING;
        }
    }

    /**
     * @param dropped requisições que não saíram porque todos os usuários estavam ocupados
     * @param byStatus respostas por código HTTP, mais {@code timeout} e {@code conexão}
     */
    public record Totals(long sent, long dropped, Map<String, Long> byStatus, Double p50Ms, Double p95Ms,
                         Double p99Ms) { }

    /**
     * Um segundo da carga. Percentis dos últimos 5 s; nulos se nada respondeu nesse intervalo.
     *
     * @param errorRps respostas 5xx, timeouts e erros de conexão (4xx de negócio não contam)
     */
    public record Tick(int second, double targetRps, double achievedRps, double errorRps, int inFlight,
                       Double p50Ms, Double p95Ms, Double p99Ms) { }
}

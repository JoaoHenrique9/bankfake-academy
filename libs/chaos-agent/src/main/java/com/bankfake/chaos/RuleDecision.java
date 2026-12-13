package com.bankfake.chaos;

import java.util.concurrent.ThreadLocalRandom;

/** Decisão de aplicar uma regra a uma chamada. {@link #apply()} dorme ou lança, conforme o tipo. */
public record RuleDecision(EndpointRule rule) {

    static final long DEFAULT_TIMEOUT_MS = 30_000;

    /** Lançada para STATUS e TIMEOUT: quem chama traduz em resposta HTTP com este status. */
    public static final class InjectedStatus extends RuntimeException {
        private final int status;

        public InjectedStatus(int status, String message) {
            super(message, null, false, false);
            this.status = status;
        }

        public int status() { return status; }
    }

    /**
     * LATENCY: dorme latência +- jitter. TIMEOUT: dorme latencyMs (padrão 30 s) e lança 504.
     * STATUS: lança o status. EXCEPTION: lança IllegalStateException. SLOW_BODY: não faz nada aqui
     * (o chamador desacelera o corpo, ver {@link #chunkDelayMs()}).
     */
    public void apply() {
        switch (rule.type()) {
            case LATENCY -> sleep(jittered());
            case TIMEOUT -> {
                sleep(rule.latencyMs() > 0 ? rule.latencyMs() : DEFAULT_TIMEOUT_MS);
                throw new InjectedStatus(504, "chaos: timeout injetado");
            }
            case STATUS -> throw new InjectedStatus(rule.status() > 0 ? rule.status() : 500,
                    "chaos: status " + rule.status() + " injetado");
            case EXCEPTION -> throw new IllegalStateException("chaos: falha injetada");
            case SLOW_BODY -> { }
        }
    }

    /** Pausa entre pedaços de 64 bytes no SLOW_BODY. */
    public long chunkDelayMs() {
        return rule.latencyMs() / 16;
    }

    private long jittered() {
        long jitter = Math.max(0, rule.jitterMs());
        long offset = jitter == 0 ? 0 : ThreadLocalRandom.current().nextLong(-jitter, jitter + 1);
        return Math.max(0, rule.latencyMs() + offset);
    }

    static void sleep(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

package com.bankfake.ops.load;

/** Contagem por milissegundo até 10 s (o timeout do cliente); acima disso cai na última faixa. Não é thread-safe. */
final class LatencyHistogram {

    static final int MAX_MS = 10_000;

    private final int[] counts = new int[MAX_MS + 1];
    private long total;

    void record(long millis) {
        counts[(int) Math.clamp(millis, 0L, (long) MAX_MS)]++;
        total++;
    }

    void add(LatencyHistogram other) {
        for (int i = 0; i < counts.length; i++) {
            counts[i] += other.counts[i];
        }
        total += other.total;
    }

    /** Menor latência que cobre {@code quantile} das amostras; nulo sem amostras. */
    Double percentile(double quantile) {
        if (total == 0) {
            return null;
        }
        long rank = Math.max(1, (long) Math.ceil(quantile * total));
        long seen = 0;
        for (int ms = 0; ms < counts.length; ms++) {
            seen += counts[ms];
            if (seen >= rank) {
                return (double) ms;
            }
        }
        return (double) MAX_MS;
    }
}

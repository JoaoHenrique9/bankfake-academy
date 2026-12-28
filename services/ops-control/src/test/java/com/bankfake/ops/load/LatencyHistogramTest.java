package com.bankfake.ops.load;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LatencyHistogramTest {

    @Test
    void percentilesOfOneToHundred() {
        LatencyHistogram h = new LatencyHistogram();
        for (int ms = 100; ms >= 1; ms--) {
            h.record(ms);
        }
        assertThat(h.percentile(0.50)).isEqualTo(50);
        assertThat(h.percentile(0.95)).isEqualTo(95);
        assertThat(h.percentile(0.99)).isEqualTo(99);
    }

    @Test
    void emptyHasNoPercentile() {
        assertThat(new LatencyHistogram().percentile(0.99)).isNull();
    }

    @Test
    void valuesAboveTheTimeoutFallInTheLastBucketAndMergeKeepsCounts() {
        LatencyHistogram a = new LatencyHistogram();
        a.record(60_000);
        LatencyHistogram b = new LatencyHistogram();
        b.record(5);
        b.add(a);
        assertThat(b.percentile(0.5)).isEqualTo(5);
        assertThat(b.percentile(1)).isEqualTo(LatencyHistogram.MAX_MS);
    }
}

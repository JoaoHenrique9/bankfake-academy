package com.bankfake.chaos.jvm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MemoryLeakFaultTest {

    private final MemoryLeakFault fault = new MemoryLeakFault();

    @AfterEach
    void cleanup() {
        fault.stop();
    }

    @Test
    void retainsAndReleases() throws InterruptedException {
        fault.start(Map.of("chunkMb", "1", "intervalMs", "100"));
        assertThat(fault.active()).isTrue();
        Thread.sleep(1500);
        assertThat(fault.retainedBytes()).isGreaterThanOrEqualTo(4L * 1024 * 1024);

        fault.stop();
        assertThat(fault.active()).isFalse();
        assertThat(fault.retainedBytes()).isZero();
    }

    @Test
    void startTwiceAndStopWhenInactiveAreNoOps() {
        fault.stop();
        fault.start(Map.of());
        fault.start(Map.of());
        assertThat(fault.active()).isTrue();
        fault.stop();
        fault.stop();
        assertThat(fault.active()).isFalse();
    }
}

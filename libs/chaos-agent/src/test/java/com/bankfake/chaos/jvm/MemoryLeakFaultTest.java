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

    @Test
    void keepsLeakingOutsideTheHeapWhenItIsFull() throws InterruptedException {
        var direct = java.lang.management.ManagementFactory.getPlatformMXBeans(
                java.lang.management.BufferPoolMXBean.class).stream()
                .filter(p -> p.getName().equals("direct")).findFirst().orElseThrow();
        long before = direct.getMemoryUsed();
        MemoryLeakFault full = new MemoryLeakFault(() -> 0.95);
        try {
            full.start(Map.of("chunkMb", "1", "intervalMs", "50"));
            Thread.sleep(600);
            assertThat(direct.getMemoryUsed() - before).isGreaterThanOrEqualTo(4L * 1024 * 1024);
        } finally {
            full.stop();
        }
    }
}

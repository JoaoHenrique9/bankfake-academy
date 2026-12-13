package com.bankfake.chaos.jvm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CpuSpikeFaultTest {

    private final CpuSpikeFault fault = new CpuSpikeFault();

    @AfterEach
    void cleanup() {
        fault.stop();
    }

    private static long cpuThreads() {
        Set<Thread> all = Thread.getAllStackTraces().keySet();
        return all.stream().filter(t -> t.getName().startsWith("chaos-cpu-") && t.isAlive()).count();
    }

    @Test
    void startsAndInterruptsThreads() {
        fault.start(Map.of("threads", "2"));
        assertThat(fault.active()).isTrue();
        assertThat(cpuThreads()).isEqualTo(2);

        fault.stop();
        assertThat(fault.active()).isFalse();
        assertThat(cpuThreads()).isZero();
    }

    @Test
    void startTwiceDoesNotAccumulateThreads() {
        fault.start(Map.of("threads", "2"));
        fault.start(Map.of("threads", "2"));
        assertThat(cpuThreads()).isEqualTo(2);
    }
}

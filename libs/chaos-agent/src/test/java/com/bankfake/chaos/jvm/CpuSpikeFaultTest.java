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
    void defaultsToOneThreadPerAvailableProcessor() {
        // o process_cpu_usage da JVM é normalizado pelos núcleos que ela vê: 2 threads fixas somem num notebook de 16
        fault.start(Map.of());
        assertThat(cpuThreads()).isEqualTo(Runtime.getRuntime().availableProcessors());
    }

    @Test
    void autoAndNonPositiveMeanAllProcessorsAndExplicitNumberWins() {
        int cores = Runtime.getRuntime().availableProcessors();
        fault.start(Map.of("threads", "auto"));
        assertThat(cpuThreads()).isEqualTo(cores);
        fault.stop();
        fault.start(Map.of("threads", "0"));
        assertThat(cpuThreads()).isEqualTo(cores);
        fault.stop();
        fault.start(Map.of("threads", "3"));
        assertThat(cpuThreads()).isEqualTo(3);
    }

    @Test
    void startTwiceDoesNotAccumulateThreads() {
        fault.start(Map.of("threads", "2"));
        fault.start(Map.of("threads", "2"));
        assertThat(cpuThreads()).isEqualTo(2);
    }
}

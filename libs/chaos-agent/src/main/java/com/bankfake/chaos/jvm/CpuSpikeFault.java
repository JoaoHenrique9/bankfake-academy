package com.bankfake.chaos.jvm;

import com.bankfake.chaos.JvmFault;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Pico de CPU: {@code threads} threads daemon em laço ocupado ({@code chaos-cpu-N}) até o {@code stop}. */
public class CpuSpikeFault implements JvmFault {

    private static final Logger log = LoggerFactory.getLogger(CpuSpikeFault.class);

    private final List<Thread> threads = new ArrayList<>();

    @Override
    public String kind() {
        return "cpu-spike";
    }

    @Override
    public synchronized void start(Map<String, String> params) {
        if (!threads.isEmpty()) {
            return;
        }
        int count = (int) Math.max(1, Params.number(params, "threads", 2));
        for (int i = 0; i < count; i++) {
            Thread t = new Thread(CpuSpikeFault::burn, "chaos-cpu-" + i);
            t.setDaemon(true);
            threads.add(t);
            t.start();
        }
        log.warn("chaos_cpu_spike_started threads={}", count);
    }

    @SuppressWarnings("unused")
    private static void burn() {
        double sink = 1;
        while (!Thread.currentThread().isInterrupted()) {
            sink = Math.sqrt(sink + 1.0001) * 1.0001;
        }
    }

    @Override
    public void stop() {
        List<Thread> toStop;
        synchronized (this) {
            toStop = new ArrayList<>(threads);
            threads.clear();
        }
        toStop.forEach(Thread::interrupt);
        for (Thread t : toStop) {
            try {
                t.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (!toStop.isEmpty()) {
            log.warn("chaos_cpu_spike_stopped");
        }
    }

    @Override
    public synchronized boolean active() {
        return !threads.isEmpty();
    }
}

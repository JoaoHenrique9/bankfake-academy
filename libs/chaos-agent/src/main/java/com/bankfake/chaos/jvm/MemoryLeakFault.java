package com.bankfake.chaos.jvm;

import com.bankfake.chaos.JvmFault;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Vazamento de memória: retém {@code chunkMb} MiB a cada {@code intervalMs} ms até o {@code stop}. */
public class MemoryLeakFault implements JvmFault {

    private static final Logger log = LoggerFactory.getLogger(MemoryLeakFault.class);
    private static final int MIB = 1024 * 1024;

    private final List<byte[]> retained = new ArrayList<>();
    private final AtomicLong retainedBytes = new AtomicLong();
    private ScheduledExecutorService scheduler;

    @Override
    public String kind() {
        return "memory-leak";
    }

    @Override
    public synchronized void start(Map<String, String> params) {
        if (scheduler != null) {
            return;
        }
        int chunkMb = (int) Math.max(1, Params.number(params, "chunkMb", 1));
        long intervalMs = Math.max(1, Params.number(params, "intervalMs", 200));
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "chaos-memory-leak");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(() -> leak(chunkMb), 0, intervalMs, TimeUnit.MILLISECONDS);
        log.warn("chaos_memory_leak_started chunkMb={} intervalMs={}", chunkMb, intervalMs);
    }

    private void leak(int chunkMb) {
        byte[] chunk = new byte[chunkMb * MIB];
        synchronized (this) {
            if (scheduler == null) {
                return; // stop concorrente: não retém mais nada
            }
            retained.add(chunk);
            retainedBytes.addAndGet(chunk.length);
        }
    }

    @Override
    public void stop() {
        ScheduledExecutorService toStop;
        synchronized (this) {
            toStop = scheduler;
            scheduler = null;
            retained.clear();
            retainedBytes.set(0);
        }
        if (toStop != null) {
            toStop.shutdownNow();
            log.warn("chaos_memory_leak_stopped");
            System.gc();
        }
    }

    @Override
    public synchronized boolean active() {
        return scheduler != null;
    }

    public long retainedBytes() {
        return retainedBytes.get();
    }
}

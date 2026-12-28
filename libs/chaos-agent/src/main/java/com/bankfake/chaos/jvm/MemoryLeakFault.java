package com.bankfake.chaos.jvm;

import com.bankfake.chaos.JvmFault;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Vazamento de memória: retém {@code chunkMb} MiB a cada {@code intervalMs} ms até o {@code stop}. Enche o heap até
 * {@link #HEAP_FULL} e continua em memória direta: o heap máximo cabe no limite do container, então só assim o
 * processo chega ao OOMKilled de verdade em vez de parar num OutOfMemoryError.
 */
public class MemoryLeakFault implements JvmFault {

    private static final Logger log = LoggerFactory.getLogger(MemoryLeakFault.class);
    private static final int MIB = 1024 * 1024;

    static final double HEAP_FULL = 0.92;

    private final DoubleSupplier heapUsage;
    private final List<Object> retained = new ArrayList<>();
    private final AtomicLong retainedBytes = new AtomicLong();
    private ScheduledExecutorService scheduler;

    public MemoryLeakFault() {
        this(MemoryLeakFault::currentHeapUsage);
    }

    MemoryLeakFault(DoubleSupplier heapUsage) {
        this.heapUsage = heapUsage;
    }

    private static double currentHeapUsage() {
        Runtime runtime = Runtime.getRuntime();
        return (double) (runtime.totalMemory() - runtime.freeMemory()) / runtime.maxMemory();
    }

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
        int bytes = chunkMb * MIB;
        Object chunk = heapUsage.getAsDouble() < HEAP_FULL ? new byte[bytes] : ByteBuffer.allocateDirect(bytes);
        synchronized (this) {
            if (scheduler == null) {
                return; // stop concorrente: não retém mais nada
            }
            retained.add(chunk);
            retainedBytes.addAndGet(bytes);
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

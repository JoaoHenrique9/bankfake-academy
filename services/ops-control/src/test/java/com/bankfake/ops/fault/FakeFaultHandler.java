package com.bankfake.ops.fault;

import com.bankfake.ops.fault.FaultDescriptor.Layer;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

class FakeFaultHandler implements FaultHandler {

    final AtomicInteger injected = new AtomicInteger();
    final AtomicInteger reverted = new AtomicInteger();
    volatile boolean failOnInject;
    volatile boolean failOnRevert;
    /** Quando definido, {@link #revert} bloqueia até a trava ser aberta (simula agente fora do ar com retry). */
    volatile java.util.concurrent.CountDownLatch revertGate;
    private final FaultDescriptor descriptor;
    private final Set<String> keys;

    FakeFaultHandler(String id, Profile minProfile, Set<String> keys) {
        this.descriptor = new FaultDescriptor(id, id, "fake " + id, Layer.CONTAINER, minProfile, true, null,
                List.of(new FaultParam("count", "Quantidade", "5")));
        this.keys = keys;
    }

    void reset() {
        injected.set(0);
        reverted.set(0);
        failOnInject = false;
        failOnRevert = false;
        java.util.concurrent.CountDownLatch gate = revertGate;
        revertGate = null;
        if (gate != null) {
            gate.countDown();
        }
    }

    @Override
    public FaultDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public void inject(Map<String, String> params) {
        injected.incrementAndGet();
        if (failOnInject) {
            throw new IllegalStateException("boom");
        }
    }

    @Override
    public void revert(Map<String, String> params) {
        java.util.concurrent.CountDownLatch gate = revertGate;
        if (gate != null) {
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        reverted.incrementAndGet();
        if (failOnRevert) {
            throw new IllegalStateException("docker indisponível");
        }
    }

    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return keys;
    }
}

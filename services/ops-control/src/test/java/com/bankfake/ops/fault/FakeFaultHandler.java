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
    /** Quando definido, {@link #inject} lança esta exceção (depois de contar). */
    volatile RuntimeException injectError;
    /** Quando definido, {@link #inject} avisa que entrou e bloqueia até a trava ser aberta. */
    volatile java.util.concurrent.CountDownLatch injectEntered;
    volatile java.util.concurrent.CountDownLatch injectGate;
    volatile java.time.Duration defaultDuration;
    final AtomicInteger aborted = new AtomicInteger();
    /** Ordem das chamadas: "inject:start", "inject:end", "revert". */
    final List<String> calls = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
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
        injectError = null;
        defaultDuration = null;
        aborted.set(0);
        calls.clear();
        java.util.concurrent.CountDownLatch injectLatch = injectGate;
        injectGate = null;
        injectEntered = null;
        if (injectLatch != null) {
            injectLatch.countDown();
        }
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
        calls.add("inject:start");
        java.util.concurrent.CountDownLatch entered = injectEntered;
        if (entered != null) {
            entered.countDown();
        }
        java.util.concurrent.CountDownLatch inGate = injectGate;
        if (inGate != null) {
            try {
                inGate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        calls.add("inject:end");
        if (injectError != null) {
            throw injectError;
        }
        if (failOnInject) {
            throw new IllegalStateException("boom");
        }
    }

    @Override
    public java.util.Optional<java.time.Duration> defaultDuration() {
        return java.util.Optional.ofNullable(defaultDuration);
    }

    @Override
    public void rollbackInject(Map<String, String> params) {
        aborted.incrementAndGet();
        revert(params);
    }

    @Override
    public void revert(Map<String, String> params) {
        calls.add("revert");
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

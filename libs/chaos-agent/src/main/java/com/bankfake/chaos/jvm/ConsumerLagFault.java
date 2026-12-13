package com.bankfake.chaos.jvm;

import com.bankfake.chaos.JvmFault;
import java.util.Map;

/** Atraso de consumidor: enquanto ativa, o {@link ConsumerChaos} dorme {@code delayMs} ms antes de cada registro. */
public class ConsumerLagFault implements JvmFault {

    static final long DEFAULT_DELAY_MS = 2000;

    private volatile long delayMs = -1;

    @Override
    public String kind() {
        return "consumer-lag";
    }

    @Override
    public synchronized void start(Map<String, String> params) {
        if (delayMs >= 0) {
            return; // já ativa: mantém os parâmetros originais
        }
        delayMs = Math.max(0, Params.number(params, "delayMs", DEFAULT_DELAY_MS));
    }

    @Override
    public synchronized void stop() {
        delayMs = -1;
    }

    @Override
    public boolean active() {
        return delayMs >= 0;
    }

    /** Atraso corrente em ms; 0 se inativa. */
    long delayMs() {
        return Math.max(0, delayMs);
    }
}

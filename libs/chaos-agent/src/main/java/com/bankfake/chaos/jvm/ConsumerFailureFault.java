package com.bankfake.chaos.jvm;

import com.bankfake.chaos.JvmFault;
import java.util.Map;

/** Falha de consumidor: enquanto ativa, o {@link ConsumerChaos} lança exceção antes do listener (retries + DLQ). */
public class ConsumerFailureFault implements JvmFault {

    private volatile boolean active;

    @Override
    public String kind() {
        return "consumer-failure";
    }

    @Override
    public void start(Map<String, String> params) {
        active = true;
    }

    @Override
    public void stop() {
        active = false;
    }

    @Override
    public boolean active() {
        return active;
    }
}

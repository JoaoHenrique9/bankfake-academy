package com.bankfake.ops.fault;

/** INJECTING: o {@code inject} do handler está em andamento e a falha ainda não pode ser corrigida. */
public enum FaultState {
    INJECTING, ACTIVE, CORRECTING, RECOVERED, RECOVERY_TIMEOUT, FAILED;

    /** Falha ainda ocupando seu alvo (conta para conflitos e para o reinício). */
    public boolean isLive() {
        return this == INJECTING || this == ACTIVE || this == CORRECTING;
    }
}

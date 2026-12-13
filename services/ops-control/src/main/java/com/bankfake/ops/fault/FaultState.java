package com.bankfake.ops.fault;

public enum FaultState {
    ACTIVE, CORRECTING, RECOVERED, RECOVERY_TIMEOUT, FAILED;

    /** Falha ainda ocupando seu alvo (conta para conflitos e para o reinício). */
    public boolean isLive() {
        return this == ACTIVE || this == CORRECTING;
    }
}

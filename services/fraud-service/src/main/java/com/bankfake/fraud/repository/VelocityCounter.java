package com.bankfake.fraud.repository;

/** Conta verificações por conta numa janela de 60 s. */
public interface VelocityCounter {

    /** Incrementa o contador da conta (TTL de 60 s definido no primeiro incremento) e devolve o novo valor. */
    long increment(String accountId);
}

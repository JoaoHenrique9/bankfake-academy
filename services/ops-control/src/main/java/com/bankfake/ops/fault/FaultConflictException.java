package com.bankfake.ops.fault;

/** Injeção recusada (HTTP 409): perfil insuficiente, falha indisponível ou conflito com outra ativa. */
public class FaultConflictException extends RuntimeException {
    public FaultConflictException(String message) {
        super(message);
    }
}

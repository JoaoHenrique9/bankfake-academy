package com.bankfake.ops.fault;

/** Falha do catálogo ou falha ativa inexistente (HTTP 404). */
public class FaultNotFoundException extends RuntimeException {
    public FaultNotFoundException(String message) {
        super(message);
    }
}

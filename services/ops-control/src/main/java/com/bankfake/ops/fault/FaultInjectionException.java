package com.bankfake.ops.fault;

/** A injeção falhou; a falha ficou em FAILED (HTTP 502). */
public class FaultInjectionException extends RuntimeException {
    private final ActiveFault fault;

    public FaultInjectionException(String message, ActiveFault fault, Throwable cause) {
        super(message, cause);
        this.fault = fault;
    }

    public ActiveFault fault() {
        return fault;
    }
}

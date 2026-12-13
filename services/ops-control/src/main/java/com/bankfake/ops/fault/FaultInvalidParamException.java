package com.bankfake.ops.fault;

/** Parâmetro de falha inválido (HTTP 400); lançada antes de qualquer registro ou efeito. */
public class FaultInvalidParamException extends RuntimeException {
    public FaultInvalidParamException(String message) {
        super(message);
    }
}

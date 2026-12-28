package com.bankfake.ops.load;

/** A carga foi aceita, mas a preparação (contas pelo gateway, regras de base) falhou: 502. */
public class LoadStartException extends RuntimeException {
    public LoadStartException(String message, Throwable cause) {
        super(message, cause);
    }
}

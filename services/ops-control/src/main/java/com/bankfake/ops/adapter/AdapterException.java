package com.bankfake.ops.adapter;

/** Falha de comunicação com um sistema externo (Docker, Toxiproxy, chaos-agent, Kafka). */
public class AdapterException extends RuntimeException {
    public AdapterException(String message, Throwable cause) {
        super(message, cause);
    }

    public AdapterException(String message) {
        super(message);
    }
}

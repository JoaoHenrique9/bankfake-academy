package com.bankfake.ops.recovery;

import java.time.Duration;

/** Espera entre leituras; substituível nos testes para não esperar tempo real. */
@FunctionalInterface
public interface Sleeper {

    void sleep(Duration duration) throws InterruptedException;
}

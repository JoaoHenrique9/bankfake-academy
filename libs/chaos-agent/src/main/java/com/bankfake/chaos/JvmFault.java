package com.bankfake.chaos;

import java.util.Map;

/** Falha de JVM; os beans desta interface são descobertos pelo {@link ChaosController}. */
public interface JvmFault {

    /** Identificador usado em {@code /chaos/jvm/{kind}} (ex.: memory-leak). */
    String kind();

    /** Inicia a falha. Deve ser idempotente: chamar de novo reconfigura sem acumular. */
    void start(Map<String, String> params);

    /** Desfaz a falha. Deve ser idempotente. */
    void stop();

    boolean active();
}

package com.bankfake.ops.recovery;

import java.util.List;

/** Resultado da espera: {@code ok} se houve leituras verdes consecutivas; {@code checks} é a última leitura. */
public record RecoveryResult(boolean ok, List<RecoveryCheck> checks) {
}

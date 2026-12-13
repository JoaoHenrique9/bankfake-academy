package com.bankfake.ops.recovery;

/** Uma verificação de uma leitura: {@code name} é {@code containers}, {@code error_rate} ou {@code cause_alerts}. */
public record RecoveryCheck(String name, boolean ok, String value) {
}

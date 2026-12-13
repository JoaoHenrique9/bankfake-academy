package com.bankfake.chaos.jvm;

import java.util.Map;

/** Leitura tolerante dos parâmetros de falha: ausente ou em branco devolve o padrão. */
final class Params {

    private Params() {
    }

    static long number(Map<String, String> params, String name, long defaultValue) {
        String value = params == null ? null : params.get(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Parâmetro '" + name + "' deve ser um número inteiro: " + value, e);
        }
    }

    static String text(Map<String, String> params, String name, String defaultValue) {
        String value = params == null ? null : params.get(name);
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }
}

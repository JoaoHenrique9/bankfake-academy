package com.bankfake.chaos;

import java.util.List;
import java.util.Map;

/** Foto do que está ativo: regras por endpoint e falhas de JVM (kind para parâmetros usados). */
public record ChaosState(List<EndpointRule> rules, Map<String, Map<String, String>> jvm) {
}

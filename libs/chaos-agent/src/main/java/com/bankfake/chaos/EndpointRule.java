package com.bankfake.chaos;

import java.time.Instant;

/**
 * Regra de falha por endpoint.
 *
 * @param method null = qualquer método
 * @param target INBOUND: padrão Ant da rota; OUTBOUND: nome do cliente (account, fraud, externalBank)
 * @param percent 0 a 100
 * @param expiresAt null = até desligar
 */
public record EndpointRule(
        String id,
        Direction direction,
        String method,
        String target,
        RuleType type,
        int percent,
        int status,
        long latencyMs,
        long jitterMs,
        Instant expiresAt) {
}

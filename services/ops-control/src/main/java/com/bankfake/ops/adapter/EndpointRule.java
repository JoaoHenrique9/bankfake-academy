package com.bankfake.ops.adapter;

import java.time.Instant;

/**
 * Espelho do {@code EndpointRule} do chaos-agent.
 *
 * @param method null = qualquer método
 * @param target INBOUND: padrão Ant da rota; OUTBOUND: nome do cliente (account, fraud, externalBank)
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

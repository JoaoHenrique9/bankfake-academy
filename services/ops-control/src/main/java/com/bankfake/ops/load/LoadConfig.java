package com.bankfake.ops.load;

import com.bankfake.ops.fault.FaultConflictException;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import com.bankfake.ops.fault.FaultInvalidParamException;
import com.bankfake.ops.fault.ProfileGuard;
import java.util.Arrays;
import java.util.List;

/**
 * Pedido de carga.
 *
 * @param peakRps usado só por RAMP e BURST
 * @param users requisições simultâneas no máximo; também o número de {@code X-User-Id} distintos
 * @param baseLatencyMs latência somada pelo chaos-agent nos endpoints do mix
 * @param baseErrorPercent respostas 500 do chaos-agent nos endpoints do mix
 * @param businessErrorPercent requisições que pedem algo inválido de propósito (404 e 422)
 */
public record LoadConfig(
        LoadPattern pattern,
        int rps,
        int peakRps,
        int users,
        int durationSeconds,
        Mix mix,
        int baseLatencyMs,
        int baseErrorPercent,
        int businessErrorPercent) {

    /** Pesos relativos, não precisam somar 100. */
    public record Mix(int balance, int transfer, int interbank, int statement, int notification) {

        public int weight(LoadOperation operation) {
            return switch (operation) {
                case BALANCE -> balance;
                case TRANSFER -> transfer;
                case INTERBANK -> interbank;
                case STATEMENT -> statement;
                case NOTIFICATION -> notification;
            };
        }

        public int total() {
            return Arrays.stream(LoadOperation.values()).mapToInt(this::weight).sum();
        }

        public List<LoadOperation> operations() {
            return Arrays.stream(LoadOperation.values()).filter(o -> weight(o) > 0).toList();
        }

        /** Operação para um sorteio em {@code [0, total())}. */
        public LoadOperation pick(int roll) {
            for (LoadOperation operation : LoadOperation.values()) {
                roll -= weight(operation);
                if (roll < 0) {
                    return operation;
                }
            }
            throw new IllegalArgumentException("sorteio fora do total do mix");
        }
    }

    static final int MAX_RPS = 200;
    static final int MAX_PEAK_RPS = 300;

    /** Recusa valores fora dos limites (400) e operações que o perfil não roda (409). */
    public void validate(Profile profile) {
        if (pattern == null) {
            throw new FaultInvalidParamException("pattern é obrigatório: CONSTANT, RAMP ou BURST");
        }
        range("rps", rps, 1, MAX_RPS);
        if (pattern != LoadPattern.CONSTANT) {
            range("peakRps", peakRps, rps, MAX_PEAK_RPS);
        }
        range("users", users, 1, 200);
        range("durationSeconds", durationSeconds, 10, 3600);
        range("baseLatencyMs", baseLatencyMs, 0, 5000);
        range("baseErrorPercent", baseErrorPercent, 0, 50);
        range("businessErrorPercent", businessErrorPercent, 0, 50);
        if (mix == null) {
            throw new FaultInvalidParamException("mix é obrigatório");
        }
        for (LoadOperation operation : LoadOperation.values()) {
            range("mix." + operation.name().toLowerCase(), mix.weight(operation), 0, 100);
        }
        if (mix.total() == 0) {
            throw new FaultInvalidParamException("o mix precisa de pelo menos um endpoint com peso maior que zero");
        }
        if (profile == Profile.lite && mix.operations().stream().anyMatch(LoadOperation::fullOnly)) {
            throw new FaultConflictException("transferência interbancária, extrato e notificações: "
                    + ProfileGuard.REQUIRES_FULL);
        }
    }

    private static void range(String name, int value, int min, int max) {
        if (value < min || value > max) {
            throw new FaultInvalidParamException(name + " deve estar entre " + min + " e " + max);
        }
    }
}

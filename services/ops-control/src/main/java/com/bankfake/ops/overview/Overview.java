package com.bankfake.ops.overview;

import com.bankfake.ops.fault.ActiveFault;
import java.time.Instant;
import java.util.List;

/** Foto da operação mostrada no Mission Control. Valores numéricos nulos significam "sem dado". */
public record Overview(
        String profile,
        Instant generatedAt,
        boolean prometheusAvailable,
        boolean dockerAvailable,
        List<Component> components,
        List<Alert> alerts,
        List<ActiveFault> incidents) {

    public enum Status { UP, DEGRADED, DOWN, UNKNOWN, BLOCKED }

    /**
     * @param reasons por que não está UP, em ordem de importância
     * @param cpuPercent % de um núcleo, como no docker stats
     * @param errorRatio razão de respostas 5xx no último minuto (0 a 1)
     */
    public record Component(
            String id,
            String name,
            Status status,
            List<String> reasons,
            Double cpuPercent,
            Double memoryMb,
            Double memoryLimitMb,
            Double rps,
            Double errorRatio,
            Double p99Ms) {
    }

    /** @param component id do componente a que o alerta se refere, ou nulo quando é da jornada inteira */
    public record Alert(
            String name,
            String family,
            String severity,
            String state,
            String component,
            String summary,
            Instant activeAt) {
    }
}

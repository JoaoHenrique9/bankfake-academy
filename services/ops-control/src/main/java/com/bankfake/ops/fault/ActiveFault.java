package com.bankfake.ops.fault;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record ActiveFault(
        String id,
        String faultId,
        Map<String, String> params,
        Instant startedAt,
        Instant expiresAt,
        FaultState state,
        Recovery recovery) {

    public record Recovery(List<Check> checks) {
        public static Recovery empty() {
            return new Recovery(List.of());
        }
    }

    public record Check(String name, boolean ok, String value) {
    }
}

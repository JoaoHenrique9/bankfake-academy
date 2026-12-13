package com.bankfake.ops.fault;

import java.util.List;

public record FaultDescriptor(
        String id,
        String name,
        String description,
        Layer layer,
        Profile minProfile,
        boolean available,
        String unavailableReason,
        List<FaultParam> params) {

    public FaultDescriptor withAvailability(boolean newAvailable, String newReason) {
        return new FaultDescriptor(id, name, description, layer, minProfile, newAvailable, newReason, params);
    }

    public enum Layer { CONTAINER, NETWORK, JVM, ENDPOINT }

    public enum Profile { lite, full }
}

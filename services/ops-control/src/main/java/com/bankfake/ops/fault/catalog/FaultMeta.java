package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultDescriptor.Layer;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import com.bankfake.ops.fault.FaultParam;
import java.util.List;

/** Identidade e texto (pt-BR) de uma falha do catálogo. */
record FaultMeta(String id, String name, String description, Layer layer, Profile minProfile, List<FaultParam> params) {

    FaultDescriptor descriptor() {
        return new FaultDescriptor(id, name, description, layer, minProfile, true, null, params);
    }

    FaultDescriptor descriptor(boolean available, String unavailableReason) {
        return new FaultDescriptor(id, name, description, layer, minProfile, available, unavailableReason, params);
    }
}

package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.PoisonPublisher;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import java.util.Map;
import java.util.Set;

/** Publica mensagens com JSON inválido em {@code transfer-events}; não há nada a desfazer (a DLQ é a prova). */
public class DlqGrowthFault implements FaultHandler {

    private final FaultMeta meta;
    private final PoisonPublisher publisher;

    DlqGrowthFault(FaultMeta meta, PoisonPublisher publisher) {
        this.meta = meta;
        this.publisher = publisher;
    }

    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor();
    }

    @Override
    public void inject(Map<String, String> params) {
        publisher.publish(Integer.parseInt(params.get("count").trim()));
    }

    @Override
    public void revert(Map<String, String> params) {
        // nada a desfazer
    }
}

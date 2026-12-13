package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.PoisonPublisher;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import com.bankfake.ops.fault.FaultInvalidParamException;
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
    public void validate(Map<String, String> params) {
        count(params);
    }

    @Override
    public void inject(Map<String, String> params) {
        publisher.publish(count(params));
    }

    private static int count(Map<String, String> params) {
        String raw = params.get("count");
        try {
            int n = Integer.parseInt(raw == null ? "" : raw.trim());
            if (n >= 1 && n <= 1000) {
                return n;
            }
        } catch (NumberFormatException e) {
            // cai na mensagem abaixo
        }
        throw new FaultInvalidParamException("count deve ser um inteiro entre 1 e 1000");
    }

    @Override
    public void revert(Map<String, String> params) {
        // nada a desfazer
    }
}

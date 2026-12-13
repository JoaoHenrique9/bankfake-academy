package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import com.bankfake.ops.fault.FaultService;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;

/**
 * "Sucesso": corrige todas as falhas ativas. O próprio registro de {@code success} já está ACTIVE quando
 * {@code inject} roda, então o {@code correctAll} o inclui: ele passa por CORRECTING e termina RECOVERED
 * (sua reversão é vazia), sem ficar ativo. O {@link FaultService} entra por {@link ObjectProvider} porque
 * ele mesmo depende de todos os handlers.
 */
public class SuccessFault implements FaultHandler {

    private final FaultMeta meta;
    private final ObjectProvider<FaultService> service;

    SuccessFault(FaultMeta meta, ObjectProvider<FaultService> service) {
        this.meta = meta;
        this.service = service;
    }

    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor();
    }

    @Override
    public void inject(Map<String, String> params) {
        service.getObject().correctAll();
    }

    @Override
    public void revert(Map<String, String> params) {
        // nada a desfazer
    }
}

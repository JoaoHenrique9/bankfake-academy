package com.bankfake.ops.fault;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Reverte as falhas deixadas por um reinício. Roda em {@code afterSingletonsInstantiated}, ou seja, antes de o
 * servidor web abrir a porta (o Tomcat só liga o conector no fim do refresh), então a API só atende depois.
 */
@Component
public class StartupReconciler implements SmartInitializingSingleton {

    private final FaultService service;

    public StartupReconciler(FaultService service) {
        this.service = service;
    }

    @Override
    public void afterSingletonsInstantiated() {
        service.reconcileOnStartup();
    }
}

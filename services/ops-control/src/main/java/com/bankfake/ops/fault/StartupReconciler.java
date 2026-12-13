package com.bankfake.ops.fault;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Reverte as falhas deixadas por um reinício. Roda em {@code afterSingletonsInstantiated}, antes de o servidor
 * web abrir a porta: aqui só se marca CORRECTING e se agenda; a reversão em si e a verificação são assíncronas
 * (o retry do agente pode levar ~60 s) e terminam depois que a API já atende.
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

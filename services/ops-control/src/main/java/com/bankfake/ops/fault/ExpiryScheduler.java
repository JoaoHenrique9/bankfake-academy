package com.bankfake.ops.fault;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reverte as falhas cujo {@code expiresAt} passou, mesmo com a UI fechada. */
@Component
public class ExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(ExpiryScheduler.class);

    private final FaultService service;

    public ExpiryScheduler(FaultService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${ops.expiry.check-interval-ms:5000}")
    public void check() {
        try {
            service.correctExpired();
        } catch (RuntimeException e) {
            log.error("Erro ao verificar falhas expiradas: {}", e.getMessage(), e);
        }
    }
}

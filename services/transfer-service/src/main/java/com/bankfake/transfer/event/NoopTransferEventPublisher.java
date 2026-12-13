package com.bankfake.transfer.event;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Perfil lite: nenhum evento é publicado e o Kafka não é necessário. */
@Component
@ConditionalOnProperty(name = "bankfake.profile", havingValue = "lite")
public class NoopTransferEventPublisher implements TransferEventPublisher {

    @Override
    public void publish(TransferEvent event) {
        // intencionalmente vazio
    }
}

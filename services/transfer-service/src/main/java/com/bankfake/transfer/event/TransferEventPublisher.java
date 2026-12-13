package com.bankfake.transfer.event;

public interface TransferEventPublisher {

    String TOPIC = "transfer-events";

    void publish(TransferEvent event);
}

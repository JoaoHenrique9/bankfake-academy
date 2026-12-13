package com.bankfake.notification.dto;

import com.bankfake.notification.model.Notification;
import java.time.Instant;

public record NotificationResponse(String eventId, String accountId, String type, String message,
        Instant createdAt) {

    public static NotificationResponse from(Notification n) {
        return new NotificationResponse(n.getEventId(), n.getAccountId(), n.getType(), n.getMessage(),
                n.getCreatedAt());
    }
}

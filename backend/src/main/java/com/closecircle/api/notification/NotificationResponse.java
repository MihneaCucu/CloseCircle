package com.closecircle.api.notification;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * The contract's {@code Notification} object. {@code data} depends on {@code type}; for zone events it is
 * {@code {memberId, displayName, zoneId, zoneName, eventAt}} and never contains coordinates.
 * {@code readAt} is always present, as null while the notification is unread.
 */
public record NotificationResponse(UUID notificationId, UUID groupId, NotificationType type, Instant createdAt,
                                   @JsonInclude(JsonInclude.Include.ALWAYS) Instant readAt, JsonNode data) {
}

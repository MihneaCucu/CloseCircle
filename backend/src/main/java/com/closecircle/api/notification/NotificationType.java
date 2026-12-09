package com.closecircle.api.notification;

/** Stored in {@code notifications.notification_type}. The registry is still open for team review. */
public enum NotificationType {
    /** A member was confirmed inside a zone they had been outside of. */
    ZONE_ENTRY,
    /** A member was confirmed outside a zone they had been inside of. */
    ZONE_EXIT
}

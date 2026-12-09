package com.closecircle.api.notification;

import java.util.List;
import java.util.UUID;

import com.closecircle.api.error.ValidationProblem;
import com.closecircle.api.error.ValidationProblem.FieldProblem;
import com.closecircle.api.pagination.PageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** A user only ever sees their own notifications; the recipient is always taken from the token. */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {
    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    public PageResponse<NotificationResponse> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return notifications.list(currentUserId(jwt), unreadOnly, limit, cursor);
    }

    /** Accepts only {@code {"read": true}}: marking a notification unread again is not supported in v1. */
    @PatchMapping(path = "/{notificationId}", consumes = "application/json")
    public NotificationResponse markRead(@PathVariable UUID notificationId, @AuthenticationPrincipal Jwt jwt,
            @RequestBody JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 1 || !body.path("read").isBoolean()
                || !body.get("read").booleanValue()) {
            throw new ValidationProblem("The only accepted body is {\"read\": true}.",
                    List.of(new FieldProblem("read", "INVALID", "Only true is accepted.")));
        }
        return notifications.markRead(currentUserId(jwt), notificationId);
    }

    private static UUID currentUserId(Jwt jwt) {
        // SecurityConfig has already verified that "sub" is a UUID.
        return UUID.fromString(jwt.getSubject());
    }
}

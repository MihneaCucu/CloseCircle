package com.closecircle.api.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.closecircle.api.error.ApiProblem;
import com.closecircle.api.pagination.KeysetCursor;
import com.closecircle.api.pagination.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stored notifications (phase 1 of docs/notification-analysis.md): the row is the source of truth, and the app
 * reads it through REST. Push and live delivery are later phases.
 */
@Service
public class NotificationService {
    private static final String COLUMNS =
            "notification_id, group_id, notification_type, payload::text AS payload, created_at, read_at";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public NotificationService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Stores one notification per other member of the group: the member who moved is not told about themself.
     * Called inside the upload's transaction. The dedupe key names the member, the zone, the direction and the
     * confirmed-change number, so processing the same change twice stores nothing new.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void zoneEvent(UUID groupId, UUID memberId, UUID zoneId, String zoneName, NotificationType type,
            Instant eventAt, int version) {
        String displayName = jdbc.queryForObject("SELECT display_name FROM users WHERE user_id = ?", String.class,
                memberId);
        var data = json.createObjectNode()
                .put("memberId", memberId.toString())
                .put("displayName", displayName)
                .put("zoneId", zoneId.toString())
                .put("zoneName", zoneName)
                .put("eventAt", eventAt.truncatedTo(ChronoUnit.MICROS).toString());
        String payload;
        try {
            payload = json.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a notification payload", e);
        }
        String dedupeKey = type + ":" + zoneId + ":" + memberId + ":" + version;
        jdbc.update("""
                INSERT INTO notifications (group_id, recipient_user_id, notification_type, payload, created_at, dedupe_key)
                SELECT ?, m.user_id, ?, ?::jsonb, ?, ?
                FROM group_members m
                WHERE m.group_id = ? AND m.user_id <> ?
                ON CONFLICT (recipient_user_id, dedupe_key) DO NOTHING
                """, groupId, type.name(), payload, utc(Instant.now()), dedupeKey, groupId, memberId);
    }

    /** The caller's notifications, newest first; only unread ones when {@code unreadOnly} is true. */
    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> list(UUID userId, boolean unreadOnly, Integer requestedLimit,
            String cursor) {
        int limit = PageResponse.clampLimit(requestedLimit);
        KeysetCursor after = KeysetCursor.decodeOrNull(cursor);
        var sql = new StringBuilder("SELECT " + COLUMNS + " FROM notifications WHERE recipient_user_id = ?\n");
        List<Object> args = new ArrayList<>(List.of(userId));
        if (unreadOnly) {
            sql.append("  AND read_at IS NULL\n");
        }
        if (after != null) {
            sql.append("  AND (created_at, notification_id) < (?, ?)\n");
            args.add(utc(after.createdAt()));
            args.add(after.id());
        }
        sql.append("ORDER BY created_at DESC, notification_id DESC LIMIT ?");
        args.add(limit + 1); // one extra row tells whether another page exists

        List<NotificationResponse> rows = jdbc.query(sql.toString(), this::toResponse, args.toArray());
        if (rows.size() <= limit) {
            return new PageResponse<>(rows, null);
        }
        List<NotificationResponse> page = List.copyOf(rows.subList(0, limit));
        NotificationResponse last = page.get(limit - 1);
        return new PageResponse<>(page, new KeysetCursor(last.createdAt(), last.notificationId()).encode());
    }

    /** Marks one of the caller's notifications read. Marking it again keeps the first read time. */
    @Transactional
    public NotificationResponse markRead(UUID userId, UUID notificationId) {
        List<NotificationResponse> updated = jdbc.query("""
                UPDATE notifications SET read_at = COALESCE(read_at, ?)
                WHERE notification_id = ? AND recipient_user_id = ?
                RETURNING\s""" + COLUMNS, this::toResponse, utc(Instant.now()), notificationId, userId);
        if (updated.isEmpty()) {
            // Someone else's notification gets the same answer as a missing one.
            throw new NotificationNotFoundException();
        }
        return updated.getFirst();
    }

    private NotificationResponse toResponse(ResultSet row, int n) throws SQLException {
        OffsetDateTime readAt = row.getObject("read_at", OffsetDateTime.class);
        JsonNode data;
        try {
            data = json.readTree(row.getString("payload"));
        } catch (JsonProcessingException e) {
            throw new SQLException("Stored notification payload is not valid JSON", e);
        }
        return new NotificationResponse(
                row.getObject("notification_id", UUID.class),
                row.getObject("group_id", UUID.class),
                NotificationType.valueOf(row.getString("notification_type")),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                readAt == null ? null : readAt.toInstant(),
                data);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
    }

    static class NotificationNotFoundException extends ApiProblem {
        NotificationNotFoundException() {
            super(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND", "Notification not found",
                    "The notification does not exist or is not yours.");
        }
    }
}

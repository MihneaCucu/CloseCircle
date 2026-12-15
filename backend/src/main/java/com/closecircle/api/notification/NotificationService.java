package com.closecircle.api.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.closecircle.api.error.ApiProblem;
import com.closecircle.api.pagination.PageResponse;
import com.closecircle.api.push.PushSender;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Stored notifications (phase 1 of docs/notification-analysis.md): the row is the source of truth, and the app
 * reads it through REST. Push and live delivery are later phases.
 */
@Service
public class NotificationService {
    /**
     * A notification created more than this long after its event is marked delayed (CF-24): the phone uploaded
     * late, so the app must show the real event time instead of letting the user think it just happened.
     */
    public static final Duration DELAYED_AFTER = Duration.ofMinutes(15);

    private static final String COLUMNS =
            "notification_id, group_id, notification_type, payload::text AS payload, created_at, read_at, event_at, seq";

    /** A row with the ordering columns that the response does not show. */
    private record Row(NotificationResponse response, Instant eventAt, long seq) { }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    private final PushSender push;

    public NotificationService(JdbcTemplate jdbc, ObjectMapper json, PushSender push) {
        this.jdbc = jdbc;
        this.json = json;
        this.push = push;
    }

    /**
     * Stores one notification per other member of the group: the member who moved is not told about themself.
     * Called inside the upload's transaction. The dedupe key names the member, the zone, the direction and the
     * confirmed-change number, so processing the same change twice stores nothing new.
     * {@code data.delayed} is decided here, once, from the time the notification is created.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void zoneEvent(UUID groupId, UUID memberId, UUID zoneId, String zoneName, NotificationType type,
            Instant eventAt, int version) {
        String displayName = jdbc.queryForObject("SELECT display_name FROM users WHERE user_id = ?", String.class,
                memberId);
        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant at = eventAt.truncatedTo(ChronoUnit.MICROS);
        var data = json.createObjectNode()
                .put("memberId", memberId.toString())
                .put("displayName", displayName)
                .put("zoneId", zoneId.toString())
                .put("zoneName", zoneName)
                .put("eventAt", at.toString())
                .put("delayed", isDelayed(at, createdAt));
        String payload;
        try {
            payload = json.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a notification payload", e);
        }
        String dedupeKey = type + ":" + zoneId + ":" + memberId + ":" + version;
        // RETURNING: only rows really inserted get a push (a replayed change inserts nothing).
        Map<UUID, UUID> inserted = new java.util.HashMap<>();
        jdbc.query("""
                INSERT INTO notifications (group_id, recipient_user_id, notification_type, payload, created_at,
                                           event_at, dedupe_key)
                SELECT ?, m.user_id, ?, ?::jsonb, ?, ?, ?
                FROM group_members m
                WHERE m.group_id = ? AND m.user_id <> ?
                ON CONFLICT (recipient_user_id, dedupe_key) DO NOTHING
                RETURNING recipient_user_id, notification_id
                """, rs -> {
                    inserted.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
                }, groupId, type.name(), payload, utc(createdAt), utc(at), dedupeKey, groupId, memberId);
        if (inserted.isEmpty()) {
            return;
        }
        // Same sentence the app builds for the Alerte row.
        String sentence = displayName + (type == NotificationType.ZONE_ENTRY ? " a ajuns la " : " a plecat de la ") + zoneName;
        // After commit, so the push never announces a notification that was rolled back.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                push.send(inserted, sentence, at.toEpochMilli());
            }
        });
    }

    /** More than {@link #DELAYED_AFTER} between the event and the notification; exactly 15 minutes is still on time. */
    static boolean isDelayed(Instant eventAt, Instant createdAt) {
        return Duration.between(eventAt, createdAt).compareTo(DELAYED_AFTER) > 0;
    }

    /**
     * The caller's notifications, newest event first; only unread ones when {@code unreadOnly} is true.
     * Ordered by when each event happened, so a late upload lands where it belongs instead of on top (T-16).
     * Events with the same time keep the order they were stored in.
     */
    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> list(UUID userId, boolean unreadOnly, Integer requestedLimit,
            String cursor) {
        int limit = PageResponse.clampLimit(requestedLimit);
        NotificationCursor after = NotificationCursor.decodeOrNull(cursor);
        var sql = new StringBuilder("SELECT " + COLUMNS + " FROM notifications WHERE recipient_user_id = ?\n");
        List<Object> args = new ArrayList<>(List.of(userId));
        if (unreadOnly) {
            sql.append("  AND read_at IS NULL\n");
        }
        if (after != null) {
            sql.append("  AND (event_at, seq) < (?, ?)\n");
            args.add(utc(after.eventAt()));
            args.add(after.seq());
        }
        sql.append("ORDER BY event_at DESC, seq DESC LIMIT ?");
        args.add(limit + 1); // one extra row tells whether another page exists

        List<Row> rows = jdbc.query(sql.toString(), this::toRow, args.toArray());
        if (rows.size() <= limit) {
            return new PageResponse<>(rows.stream().map(Row::response).toList(), null);
        }
        List<Row> page = rows.subList(0, limit);
        Row last = page.get(limit - 1);
        return new PageResponse<>(page.stream().map(Row::response).toList(),
                new NotificationCursor(last.eventAt(), last.seq()).encode());
    }

    /** Marks one of the caller's notifications read. Marking it again keeps the first read time. */
    @Transactional
    public NotificationResponse markRead(UUID userId, UUID notificationId) {
        List<NotificationResponse> updated = jdbc.query("""
                UPDATE notifications SET read_at = COALESCE(read_at, ?)
                WHERE notification_id = ? AND recipient_user_id = ?
                RETURNING\s""" + COLUMNS, this::toRow, utc(Instant.now()), notificationId, userId)
                .stream().map(Row::response).toList();
        if (updated.isEmpty()) {
            // Someone else's notification gets the same answer as a missing one.
            throw new NotificationNotFoundException();
        }
        return updated.getFirst();
    }

    private Row toRow(ResultSet row, int n) throws SQLException {
        return new Row(toResponse(row), row.getObject("event_at", OffsetDateTime.class).toInstant(), row.getLong("seq"));
    }

    private NotificationResponse toResponse(ResultSet row) throws SQLException {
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

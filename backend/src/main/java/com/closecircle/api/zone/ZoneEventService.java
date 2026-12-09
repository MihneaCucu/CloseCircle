package com.closecircle.api.zone;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.closecircle.api.notification.NotificationService;
import com.closecircle.api.notification.NotificationType;
import com.closecircle.api.zone.ZonePresence.Side;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns accepted location points into zone entries and exits (SCRUM-24, T-13).
 * Runs inside the upload's transaction, after the point is stored. The upload already holds a lock on the
 * member's membership row, so two points of the same member are never processed at the same time.
 */
@Service
public class ZoneEventService {
    /** Points less precise than this are stored but never move a member in or out of a zone (CF-16, SE-05). */
    static final double MAX_ACCURACY_M = 500;

    private static final double EARTH_RADIUS_M = 6_371_008.8;

    private record ActiveZone(UUID id, String name, double latitude, double longitude, int radiusM) { }

    private final JdbcTemplate jdbc;
    private final NotificationService notifications;

    public ZoneEventService(JdbcTemplate jdbc, NotificationService notifications) {
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    /** Checks one newly stored point against every enabled zone of the group. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void process(UUID groupId, UUID userId, double latitude, double longitude, Double accuracyM,
            Instant recordedAt) {
        if (accuracyM != null && accuracyM > MAX_ACCURACY_M) {
            return;
        }
        List<ActiveZone> zones = jdbc.query("""
                SELECT zone_id, name, latitude, longitude, radius_m FROM zones WHERE group_id = ? AND enabled
                """, (rs, n) -> new ActiveZone(rs.getObject("zone_id", UUID.class), rs.getString("name"),
                rs.getDouble("latitude"), rs.getDouble("longitude"), rs.getInt("radius_m")), groupId);
        var confirmed = new ArrayList<ConfirmedEvent>();
        for (ActiveZone zone : zones) {
            Side side = distanceM(latitude, longitude, zone.latitude(), zone.longitude()) <= zone.radiusM()
                    ? Side.INSIDE : Side.OUTSIDE;
            ZonePresence.Event event = advance(zone.id(), groupId, userId, side, recordedAt);
            if (event != null) {
                confirmed.add(new ConfirmedEvent(zone, event));
            }
        }
        // One point can leave one zone and enter another (adjacent zones); both events then have the same time.
        // Storing exits first keeps "left school, then arrived home" in that order in every list (T-16).
        confirmed.sort(Comparator.comparing((ConfirmedEvent e) -> e.event().at())
                .thenComparing(e -> e.event().side() == Side.INSIDE));
        for (ConfirmedEvent e : confirmed) {
            notifications.zoneEvent(groupId, userId, e.zone().id(), e.zone().name(),
                    e.event().side() == Side.INSIDE ? NotificationType.ZONE_ENTRY : NotificationType.ZONE_EXIT,
                    e.event().at(), e.event().version());
        }
    }

    private record ConfirmedEvent(ActiveZone zone, ZonePresence.Event event) { }

    /** Applies the point to the stored state for this member and zone and saves the result. */
    private ZonePresence.Event advance(UUID zoneId, UUID groupId, UUID userId, Side side, Instant recordedAt) {
        List<ZonePresence> stored = jdbc.query("""
                SELECT confirmed_state, candidate_state, candidate_count, candidate_since, last_recorded_at, version
                FROM zone_presence WHERE zone_id = ? AND user_id = ?
                """, ZoneEventService::presence, zoneId, userId);
        ZonePresence.Step step = stored.isEmpty()
                ? new ZonePresence.Step(ZonePresence.first(side, recordedAt), null)
                : stored.getFirst().apply(side, recordedAt);
        ZonePresence p = step.next();
        jdbc.update("""
                INSERT INTO zone_presence (zone_id, group_id, user_id, confirmed_state, candidate_state,
                                           candidate_count, candidate_since, last_recorded_at, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (zone_id, user_id) DO UPDATE SET
                    confirmed_state = EXCLUDED.confirmed_state, candidate_state = EXCLUDED.candidate_state,
                    candidate_count = EXCLUDED.candidate_count, candidate_since = EXCLUDED.candidate_since,
                    last_recorded_at = EXCLUDED.last_recorded_at, version = EXCLUDED.version
                """, zoneId, groupId, userId, name(p.confirmed()), name(p.candidate()), p.candidateCount(),
                utc(p.candidateSince()), utc(p.lastRecordedAt()), p.version());
        return step.event();
    }

    /** Great-circle distance (haversine). Accurate to well under a metre at zone sizes. */
    static double distanceM(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    private static ZonePresence presence(ResultSet rs, int row) throws SQLException {
        return new ZonePresence(side(rs.getString("confirmed_state")), side(rs.getString("candidate_state")),
                rs.getInt("candidate_count"), instant(rs, "candidate_since"), instant(rs, "last_recorded_at"),
                rs.getInt("version"));
    }

    private static Side side(String value) {
        return value == null ? null : Side.valueOf(value);
    }

    private static String name(Side side) {
        return side == null ? null : side.name();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}

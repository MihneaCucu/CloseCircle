package com.closecircle.api.zone;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.closecircle.api.error.ApiProblem;
import com.closecircle.api.group.GroupAccess;
import com.closecircle.api.pagination.KeysetCursor;
import com.closecircle.api.pagination.PageResponse;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Zone CRUD for one group (SCRUM-23). Every member can read the group's zones; only its owner and admins can
 * create, change or delete them. Roles are always read from the database, never from the request.
 */
@Service
public class ZoneService {
    private final ZoneRepository zones;
    private final GroupAccess access;
    private final JdbcTemplate jdbc;

    public ZoneService(ZoneRepository zones, GroupAccess access, JdbcTemplate jdbc) {
        this.zones = zones;
        this.access = access;
        this.jdbc = jdbc;
    }

    @Transactional
    public ZoneResponse create(UUID groupId, UUID callerId, ZoneRequest request) {
        access.requireOwnerOrAdmin(groupId, callerId);
        var zone = new Zone(groupId, callerId, request.name(), request.latitude(), request.longitude(),
                request.radiusM(), request.enabled(), Instant.now());
        return zones.saveAndFlush(zone).toResponse();
    }

    /** The group's zones, newest first, with the same keyset pagination as the other lists. */
    @Transactional(readOnly = true)
    public PageResponse<ZoneResponse> list(UUID groupId, UUID callerId, Integer requestedLimit, String cursor) {
        access.requireMember(groupId, callerId);
        int limit = PageResponse.clampLimit(requestedLimit);
        KeysetCursor after = KeysetCursor.decodeOrNull(cursor);

        var sql = new StringBuilder("""
                SELECT zone_id, group_id, name, latitude, longitude, radius_m, enabled, created_by, created_at
                FROM zones
                WHERE group_id = ?
                """);
        List<Object> args = new ArrayList<>(List.of(groupId));
        if (after != null) {
            sql.append("  AND (created_at, zone_id) < (?, ?)\n");
            args.add(OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC));
            args.add(after.id());
        }
        sql.append("ORDER BY created_at DESC, zone_id DESC LIMIT ?");
        args.add(limit + 1); // one extra row tells whether another page exists

        List<ZoneResponse> rows = jdbc.query(sql.toString(), (row, n) -> new ZoneResponse(
                row.getObject("zone_id", UUID.class),
                row.getObject("group_id", UUID.class),
                row.getString("name"),
                new ZoneResponse.Center(row.getDouble("latitude"), row.getDouble("longitude")),
                row.getInt("radius_m"),
                row.getBoolean("enabled"),
                row.getObject("created_by", UUID.class),
                row.getObject("created_at", OffsetDateTime.class).toInstant()), args.toArray());
        if (rows.size() <= limit) {
            return new PageResponse<>(rows, null);
        }
        List<ZoneResponse> page = List.copyOf(rows.subList(0, limit));
        ZoneResponse last = page.get(limit - 1);
        return new PageResponse<>(page, new KeysetCursor(last.createdAt(), last.zoneId()).encode());
    }

    @Transactional
    public ZoneResponse update(UUID groupId, UUID zoneId, UUID callerId, ZoneRequest change) {
        access.requireOwnerOrAdmin(groupId, callerId);
        Zone zone = zones.findByIdAndGroupId(zoneId, groupId).orElseThrow(ZoneNotFoundException::new);
        zone.apply(change);
        ZoneResponse saved = zones.saveAndFlush(zone).toResponse();
        if (change.latitude() != null || change.radiusM() != null || change.enabled() != null) {
            // Who is inside was worked out for the old circle. Start again, quietly: the next points set a new
            // baseline, so moving a zone onto someone does not announce that they "arrived".
            jdbc.update("DELETE FROM zone_presence WHERE zone_id = ?", zoneId);
        }
        return saved;
    }

    @Transactional
    public void delete(UUID groupId, UUID zoneId, UUID callerId) {
        access.requireOwnerOrAdmin(groupId, callerId);
        Zone zone = zones.findByIdAndGroupId(zoneId, groupId).orElseThrow(ZoneNotFoundException::new);
        zones.delete(zone);
    }

    static class ZoneNotFoundException extends ApiProblem {
        ZoneNotFoundException() {
            super(HttpStatus.NOT_FOUND, "ZONE_NOT_FOUND", "Zone not found",
                    "The zone does not exist in this group.");
        }
    }
}

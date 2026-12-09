package com.closecircle.api.zone;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Maps the {@code zones} table from Flyway migration V1: a named circle that belongs to one group. */
@Entity
@Table(name = "zones")
public class Zone {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "zone_id")
    private UUID id;

    @Column(name = "group_id", nullable = false, updatable = false)
    private UUID groupId;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "latitude", nullable = false)
    private double latitude;

    @Column(name = "longitude", nullable = false)
    private double longitude;

    @Column(name = "radius_m", nullable = false)
    private int radiusM;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Zone() {
    }

    public Zone(UUID groupId, UUID createdBy, String name, double latitude, double longitude, int radiusM,
            boolean enabled, Instant now) {
        this.groupId = groupId;
        this.createdBy = createdBy;
        this.name = name;
        this.latitude = latitude;
        this.longitude = longitude;
        this.radiusM = radiusM;
        this.enabled = enabled;
        // PostgreSQL keeps microseconds; truncating here makes the response match what a later read returns.
        this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    /** Applies only the fields the request supplied. */
    void apply(ZoneRequest change) {
        if (change.name() != null) {
            name = change.name();
        }
        if (change.latitude() != null) {
            latitude = change.latitude();
            longitude = change.longitude();
        }
        if (change.radiusM() != null) {
            radiusM = change.radiusM();
        }
        if (change.enabled() != null) {
            enabled = change.enabled();
        }
    }

    ZoneResponse toResponse() {
        return new ZoneResponse(id, groupId, name, new ZoneResponse.Center(latitude, longitude), radiusM, enabled,
                createdBy, createdAt);
    }

    public UUID getId() {
        return id;
    }

    public UUID getGroupId() {
        return groupId;
    }

    /** Leaves the coordinates out: precise positions must never reach the logs. */
    @Override
    public String toString() {
        return "Zone[id=" + id + ", groupId=" + groupId + "]";
    }
}

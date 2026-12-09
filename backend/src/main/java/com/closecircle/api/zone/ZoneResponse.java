package com.closecircle.api.zone;

import java.time.Instant;
import java.util.UUID;

/** The contract's {@code Zone} object (docs/api-contract.md, section "Zones"). */
public record ZoneResponse(UUID zoneId, UUID groupId, String name, Center center, int radiusM, boolean enabled,
                           UUID createdBy, Instant createdAt) {

    public record Center(double latitude, double longitude) { }
}

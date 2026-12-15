package com.closecircle.api.simulator;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/** The contract's {@code Scenario} object. {@code stoppedAt} is always present, as null unless it was stopped. */
public record ScenarioResponse(UUID scenarioId, UUID groupId, ScenarioType scenario, List<UUID> members,
                               ScenarioStatus status, Instant startedAt, Instant endsAt,
                               @JsonInclude(JsonInclude.Include.ALWAYS) Instant stoppedAt) {
}

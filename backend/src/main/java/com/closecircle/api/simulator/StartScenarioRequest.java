package com.closecircle.api.simulator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.closecircle.api.error.ValidationProblem;
import com.closecircle.api.error.ValidationProblem.FieldProblem;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * The body of {@code POST /admin/simulator/scenarios}. Parsed by hand, like the zone body, so that wrong types
 * are rejected instead of coerced and unknown fields are refused. Every field is required.
 *
 * @param members the group members whose synthetic accounts the simulator will move, without duplicates
 */
public record StartScenarioRequest(UUID groupId, ScenarioType scenario, List<UUID> members, int durationSeconds) {
    static final int MAX_MEMBERS = 10;
    static final int MIN_DURATION_SECONDS = 10;
    static final int MAX_DURATION_SECONDS = 3600;
    private static final Set<String> FIELDS = Set.of("groupId", "scenario", "members", "durationSeconds");

    static StartScenarioRequest parse(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new ValidationProblem("The request body must be a JSON object.", List.of());
        }
        var errors = new ArrayList<FieldProblem>();
        body.fieldNames().forEachRemaining(field -> {
            if (!FIELDS.contains(field)) {
                errors.add(new FieldProblem(field, "UNKNOWN_FIELD", "This field is not accepted."));
            }
        });
        UUID groupId = uuid(body.get("groupId"), "groupId", errors);
        ScenarioType scenario = scenario(body.get("scenario"), errors);
        List<UUID> members = members(body.get("members"), errors);
        Integer duration = duration(body.get("durationSeconds"), errors);
        if (!errors.isEmpty()) {
            throw new ValidationProblem(errors);
        }
        return new StartScenarioRequest(groupId, scenario, members, duration);
    }

    private static UUID uuid(JsonNode value, String field, List<FieldProblem> errors) {
        if (value == null || value.isNull()) {
            errors.add(new FieldProblem(field, "REQUIRED", "This field is required."));
            return null;
        }
        if (value.isTextual()) {
            try {
                UUID id = UUID.fromString(value.textValue());
                // UUID.fromString accepts shortened forms such as "1-2-3-4-5"; only the canonical form is valid.
                if (id.toString().equalsIgnoreCase(value.textValue())) {
                    return id;
                }
            } catch (IllegalArgumentException ignored) {
                // reported below
            }
        }
        errors.add(new FieldProblem(field, "INVALID_FORMAT", "This field must be a UUID."));
        return null;
    }

    private static ScenarioType scenario(JsonNode value, List<FieldProblem> errors) {
        if (value == null || value.isNull()) {
            errors.add(new FieldProblem("scenario", "REQUIRED", "Scenario is required."));
            return null;
        }
        if (value.isTextual()) {
            for (ScenarioType type : ScenarioType.values()) {
                if (type.name().equals(value.textValue())) {
                    return type;
                }
            }
        }
        errors.add(new FieldProblem("scenario", "INVALID", "Unknown scenario."));
        return null;
    }

    private static List<UUID> members(JsonNode value, List<FieldProblem> errors) {
        if (value == null || value.isNull()) {
            errors.add(new FieldProblem("members", "REQUIRED", "Members are required."));
            return null;
        }
        if (!value.isArray()) {
            errors.add(new FieldProblem("members", "INVALID", "Members must be an array of user IDs."));
            return null;
        }
        if (value.isEmpty() || value.size() > MAX_MEMBERS) {
            errors.add(new FieldProblem("members", "INVALID_LENGTH", "Choose between 1 and 10 members."));
            return null;
        }
        int before = errors.size();
        var ids = new LinkedHashSet<UUID>();
        for (int i = 0; i < value.size(); i++) {
            UUID id = uuid(value.get(i), "members[" + i + "]", errors);
            if (id != null && !ids.add(id)) {
                errors.add(new FieldProblem("members[" + i + "]", "DUPLICATE", "This member is listed twice."));
            }
        }
        return errors.size() == before ? List.copyOf(ids) : null;
    }

    private static Integer duration(JsonNode value, List<FieldProblem> errors) {
        if (value == null || value.isNull()) {
            errors.add(new FieldProblem("durationSeconds", "REQUIRED", "Duration is required."));
            return null;
        }
        if (!value.isIntegralNumber()) {
            errors.add(new FieldProblem("durationSeconds", "INVALID", "Duration must be a whole number of seconds."));
            return null;
        }
        if (!value.canConvertToInt() || value.intValue() < MIN_DURATION_SECONDS
                || value.intValue() > MAX_DURATION_SECONDS) {
            errors.add(new FieldProblem("durationSeconds", "OUT_OF_RANGE",
                    "Duration must be between 10 and 3600 seconds."));
            return null;
        }
        return value.intValue();
    }
}

package com.closecircle.api.zone;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.closecircle.api.error.ValidationProblem;
import com.closecircle.api.error.ValidationProblem.FieldProblem;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * The body of {@code POST} (all fields but {@code enabled} required) or {@code PATCH} (any non-empty subset)
 * on {@code /groups/{groupId}/zones}. A null field means "not supplied".
 * Parsed by hand, like the sharing and location bodies, so that {@code 1.5}, {@code "250"} or {@code true}
 * are rejected instead of being coerced, and so that unknown fields are refused.
 * Error messages never repeat the submitted values, since coordinates must not be echoed.
 */
public record ZoneRequest(String name, Double latitude, Double longitude, Integer radiusM, Boolean enabled) {
    static final int MAX_NAME_CHARS = 100;
    static final int MIN_RADIUS_M = 10;
    static final int MAX_RADIUS_M = 100_000;
    private static final Set<String> FIELDS = Set.of("name", "center", "radiusM", "enabled");
    private static final Set<String> CENTER_FIELDS = Set.of("latitude", "longitude");

    static ZoneRequest forCreate(JsonNode body) {
        return parse(body, true);
    }

    static ZoneRequest forUpdate(JsonNode body) {
        return parse(body, false);
    }

    private static ZoneRequest parse(JsonNode body, boolean create) {
        if (body == null || !body.isObject()) {
            throw new ValidationProblem("The request body must be a JSON object.", List.of());
        }
        var errors = new ArrayList<FieldProblem>();
        body.fieldNames().forEachRemaining(field -> {
            if (!FIELDS.contains(field)) {
                errors.add(new FieldProblem(field, "UNKNOWN_FIELD", "This field is not accepted."));
            }
        });
        if (!create && body.isEmpty()) {
            throw new ValidationProblem("Send at least one of name, center, radiusM or enabled.", List.of());
        }

        String name = name(body.get("name"), create, errors);
        double[] center = center(body.get("center"), create, errors);
        Integer radius = radius(body.get("radiusM"), create, errors);
        Boolean enabled = enabled(body.get("enabled"), errors);
        if (!errors.isEmpty()) {
            throw new ValidationProblem(errors);
        }
        return new ZoneRequest(name, center == null ? null : center[0], center == null ? null : center[1], radius,
                // A new zone is active unless the request says otherwise.
                enabled == null && create ? Boolean.TRUE : enabled);
    }

    private static String name(JsonNode value, boolean required, List<FieldProblem> errors) {
        if (value == null) {
            if (required) {
                errors.add(new FieldProblem("name", "REQUIRED", "Name is required."));
            }
            return null;
        }
        if (!value.isTextual()) {
            errors.add(new FieldProblem("name", "INVALID", "Name must be a string."));
            return null;
        }
        String name = value.textValue().strip();
        if (name.isEmpty()) {
            errors.add(new FieldProblem("name", "REQUIRED", "Name must not be blank."));
        } else if (name.codePointCount(0, name.length()) > MAX_NAME_CHARS) {
            // Counted in characters, as PostgreSQL's VARCHAR(100) counts them.
            errors.add(new FieldProblem("name", "INVALID_LENGTH", "Name must be at most 100 characters."));
        }
        return name;
    }

    /** Returns {latitude, longitude}, or null when the center is missing or invalid. */
    private static double[] center(JsonNode value, boolean required, List<FieldProblem> errors) {
        if (value == null) {
            if (required) {
                errors.add(new FieldProblem("center", "REQUIRED", "Center is required."));
            }
            return null;
        }
        if (!value.isObject()) {
            errors.add(new FieldProblem("center", "INVALID", "Center must be an object with latitude and longitude."));
            return null;
        }
        int before = errors.size();
        value.fieldNames().forEachRemaining(field -> {
            if (!CENTER_FIELDS.contains(field)) {
                errors.add(new FieldProblem("center." + field, "UNKNOWN_FIELD", "This field is not accepted."));
            }
        });
        Double latitude = coordinate(value.get("latitude"), "center.latitude", 90, errors);
        Double longitude = coordinate(value.get("longitude"), "center.longitude", 180, errors);
        return errors.size() == before ? new double[] {latitude, longitude} : null;
    }

    private static Double coordinate(JsonNode value, String field, double limit, List<FieldProblem> errors) {
        if (value == null) {
            errors.add(new FieldProblem(field, "REQUIRED", "This coordinate is required."));
            return null;
        }
        if (!value.isNumber() || !Double.isFinite(value.doubleValue())) {
            errors.add(new FieldProblem(field, "INVALID", "This coordinate must be a number."));
            return null;
        }
        double degrees = value.doubleValue();
        if (degrees < -limit || degrees > limit) {
            errors.add(new FieldProblem(field, "OUT_OF_RANGE",
                    "This coordinate must be between -" + (int) limit + " and " + (int) limit + "."));
            return null;
        }
        return degrees;
    }

    private static Integer radius(JsonNode value, boolean required, List<FieldProblem> errors) {
        if (value == null) {
            if (required) {
                errors.add(new FieldProblem("radiusM", "REQUIRED", "Radius is required."));
            }
            return null;
        }
        if (!value.isIntegralNumber()) {
            errors.add(new FieldProblem("radiusM", "INVALID", "Radius must be a whole number of metres."));
            return null;
        }
        if (!value.canConvertToInt() || value.intValue() < MIN_RADIUS_M || value.intValue() > MAX_RADIUS_M) {
            errors.add(new FieldProblem("radiusM", "OUT_OF_RANGE", "Radius must be between 10 and 100000 metres."));
            return null;
        }
        return value.intValue();
    }

    private static Boolean enabled(JsonNode value, List<FieldProblem> errors) {
        if (value == null) {
            return null;
        }
        if (!value.isBoolean()) {
            errors.add(new FieldProblem("enabled", "INVALID", "Enabled must be true or false."));
            return null;
        }
        return value.booleanValue();
    }
}

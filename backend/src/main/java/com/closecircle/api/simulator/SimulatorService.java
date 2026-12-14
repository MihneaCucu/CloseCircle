package com.closecircle.api.simulator;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.closecircle.api.error.ApiProblem;
import com.closecircle.api.error.ValidationProblem;
import com.closecircle.api.error.ValidationProblem.FieldProblem;
import com.closecircle.api.group.GroupAccess;
import com.closecircle.api.pagination.KeysetCursor;
import com.closecircle.api.pagination.PageResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records which simulator scenario an owner or admin started, and whether it should still run (SCRUM-26, T-06).
 * The backend never moves anyone: the local simulator polls this state and uploads the synthetic members' points
 * through the normal location route, logged in as each of them. Only exists when {@code SIMULATOR_ENABLED=true}.
 */
@Service
@ConditionalOnProperty(name = "closecircle.simulator.enabled", havingValue = "true")
public class SimulatorService {
    private static final String COLUMNS =
            "scenario_id, group_id, scenario, member_ids, status, started_at, ends_at, stopped_at";

    private final JdbcTemplate jdbc;
    private final GroupAccess access;
    /** Only accounts whose email ends with "@" + this domain can be moved by a scenario. */
    private final String accountDomain;

    public SimulatorService(JdbcTemplate jdbc, GroupAccess access,
            @Value("${closecircle.simulator.account-domain:example.invalid}") String accountDomain) {
        if (accountDomain == null || accountDomain.isBlank() || accountDomain.contains("@")) {
            throw new IllegalArgumentException("closecircle.simulator.account-domain must be a bare domain name");
        }
        this.jdbc = jdbc;
        this.access = access;
        this.accountDomain = accountDomain.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Starts a scenario for members of the caller's group. Every member must be in the group and use a synthetic
     * account, so a scenario can never be about a real person. A group runs one scenario at a time.
     */
    @Transactional
    public ScenarioResponse start(UUID callerId, StartScenarioRequest request) {
        UUID groupId = request.groupId();
        access.requireOwnerOrAdmin(groupId, callerId);
        // Two starts for the same group wait for each other here, so both cannot pass the "already running" check.
        jdbc.queryForObject("SELECT group_id FROM groups WHERE group_id = ? FOR UPDATE", UUID.class, groupId);

        var errors = new ArrayList<FieldProblem>();
        for (int i = 0; i < request.members().size(); i++) {
            List<String> email = jdbc.queryForList("""
                    SELECT u.email FROM group_members m JOIN users u ON u.user_id = m.user_id
                    WHERE m.group_id = ? AND m.user_id = ?
                    """, String.class, groupId, request.members().get(i));
            if (email.isEmpty()) {
                errors.add(new FieldProblem("members[" + i + "]", "NOT_A_MEMBER", "This user is not in the group."));
            } else if (!email.getFirst().toLowerCase(Locale.ROOT).endsWith("@" + accountDomain)) {
                errors.add(new FieldProblem("members[" + i + "]", "NOT_SYNTHETIC",
                        "Only synthetic test accounts can take part in a scenario."));
            }
        }
        if (!errors.isEmpty()) {
            throw new ValidationProblem(errors);
        }

        Instant now = now();
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM simulator_scenarios
                               WHERE group_id = ? AND status = 'RUNNING' AND ends_at > ?)
                """, Boolean.class, groupId, utc(now)))) {
            throw new ScenarioAlreadyRunningException();
        }
        return jdbc.queryForObject("""
                INSERT INTO simulator_scenarios (scenario_id, group_id, scenario, member_ids, started_by, status,
                                                 started_at, ends_at)
                VALUES (?, ?, ?, CAST(? AS uuid[]), ?, 'RUNNING', ?, ?)
                RETURNING\s""" + COLUMNS, (rs, n) -> scenario(rs, now),
                UUID.randomUUID(), groupId, request.scenario().name(), uuidArray(request.members()), callerId,
                utc(now), utc(now.plus(Duration.ofSeconds(request.durationSeconds()))));
    }

    @Transactional(readOnly = true)
    public ScenarioResponse get(UUID callerId, UUID scenarioId) {
        Instant now = now();
        ScenarioResponse scenario = find(scenarioId, "", now);
        requireOperator(scenario.groupId(), callerId);
        return scenario;
    }

    /**
     * Stops a running scenario; the simulator sees it on its next poll and stops moving the members.
     * Stopping a scenario that already stopped or completed changes nothing.
     */
    @Transactional
    public void stop(UUID callerId, UUID scenarioId) {
        Instant now = now();
        ScenarioResponse scenario = find(scenarioId, " FOR UPDATE", now);
        requireOperator(scenario.groupId(), callerId);
        if (scenario.status() == ScenarioStatus.RUNNING) {
            jdbc.update("UPDATE simulator_scenarios SET status = 'STOPPED', stopped_at = ? WHERE scenario_id = ?",
                    utc(now), scenarioId);
        }
    }

    /** The group's scenarios, newest first, optionally only those in one status. Owner or admin only. */
    @Transactional(readOnly = true)
    public PageResponse<ScenarioResponse> list(UUID callerId, UUID groupId, ScenarioStatus status,
            Integer requestedLimit, String encodedCursor) {
        access.requireOwnerOrAdmin(groupId, callerId);
        int limit = PageResponse.clampLimit(requestedLimit);
        KeysetCursor after = KeysetCursor.decodeOrNull(encodedCursor);
        Instant now = now();

        var sql = new StringBuilder("SELECT " + COLUMNS + " FROM simulator_scenarios WHERE group_id = ?\n");
        List<Object> args = new ArrayList<>(List.of(groupId));
        if (status == ScenarioStatus.STOPPED) {
            sql.append("  AND status = 'STOPPED'\n");
        } else if (status != null) {
            // COMPLETED is not stored: it is a RUNNING row whose end time has passed.
            sql.append(status == ScenarioStatus.RUNNING
                    ? "  AND status = 'RUNNING' AND ends_at > ?\n"
                    : "  AND status = 'RUNNING' AND ends_at <= ?\n");
            args.add(utc(now));
        }
        if (after != null) {
            sql.append("  AND (started_at, scenario_id) < (?, ?)\n");
            args.add(utc(after.createdAt()));
            args.add(after.id());
        }
        sql.append("ORDER BY started_at DESC, scenario_id DESC LIMIT ?");
        args.add(limit + 1); // one extra row tells whether another page exists

        List<ScenarioResponse> rows = jdbc.query(sql.toString(), (rs, n) -> scenario(rs, now), args.toArray());
        if (rows.size() <= limit) {
            return new PageResponse<>(rows, null);
        }
        List<ScenarioResponse> page = List.copyOf(rows.subList(0, limit));
        ScenarioResponse last = page.get(limit - 1);
        return new PageResponse<>(page, new KeysetCursor(last.startedAt(), last.scenarioId()).encode());
    }

    private ScenarioResponse find(UUID scenarioId, String lock, Instant now) {
        List<ScenarioResponse> found = jdbc.query(
                "SELECT " + COLUMNS + " FROM simulator_scenarios WHERE scenario_id = ?" + lock,
                (rs, n) -> scenario(rs, now), scenarioId);
        if (found.isEmpty()) {
            throw new ScenarioNotFoundException();
        }
        return found.getFirst();
    }

    /** Outsiders get the same 404 as for a scenario that doesn't exist; plain members get 403. */
    private void requireOperator(UUID groupId, UUID callerId) {
        try {
            access.requireOwnerOrAdmin(groupId, callerId);
        } catch (GroupAccess.GroupNotFoundException e) {
            throw new ScenarioNotFoundException();
        }
    }

    private static ScenarioResponse scenario(ResultSet rs, Instant now) throws SQLException {
        Instant endsAt = instant(rs, "ends_at");
        ScenarioStatus status = ScenarioStatus.valueOf(rs.getString("status"));
        if (status == ScenarioStatus.RUNNING && !endsAt.isAfter(now)) {
            status = ScenarioStatus.COMPLETED;
        }
        Array members = rs.getArray("member_ids");
        return new ScenarioResponse(rs.getObject("scenario_id", UUID.class), rs.getObject("group_id", UUID.class),
                ScenarioType.valueOf(rs.getString("scenario")), List.of((UUID[]) members.getArray()), status,
                instant(rs, "started_at"), endsAt, instant(rs, "stopped_at"));
    }

    private static String uuidArray(List<UUID> ids) {
        return "{" + String.join(",", ids.stream().map(UUID::toString).toList()) + "}";
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    static class ScenarioNotFoundException extends ApiProblem {
        ScenarioNotFoundException() {
            super(HttpStatus.NOT_FOUND, "SCENARIO_NOT_FOUND", "Scenario not found",
                    "The scenario does not exist or you cannot operate the simulator in its group.");
        }
    }

    static class ScenarioAlreadyRunningException extends ApiProblem {
        ScenarioAlreadyRunningException() {
            super(HttpStatus.CONFLICT, "SCENARIO_ALREADY_RUNNING", "Scenario already running",
                    "This group already has a running scenario. Stop it or wait until it ends.");
        }
    }
}

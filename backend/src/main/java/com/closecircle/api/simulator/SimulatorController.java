package com.closecircle.api.simulator;

import java.util.List;
import java.util.UUID;

import com.closecircle.api.error.ValidationProblem;
import com.closecircle.api.error.ValidationProblem.FieldProblem;
import com.closecircle.api.pagination.PageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Starts, reads and stops simulator scenarios (docs/simulator.md). Every route needs the OWNER or ADMIN role in the
 * scenario's group. The routes only exist when {@code SIMULATOR_ENABLED=true}; otherwise they answer 404 like any
 * unknown path, which is how production runs.
 */
@RestController
@RequestMapping("/api/v1/admin/simulator/scenarios")
@ConditionalOnProperty(name = "closecircle.simulator.enabled", havingValue = "true")
public class SimulatorController {
    private final SimulatorService simulator;

    public SimulatorController(SimulatorService simulator) {
        this.simulator = simulator;
    }

    @PostMapping(consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    public ScenarioResponse start(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body) {
        return simulator.start(currentUserId(jwt), StartScenarioRequest.parse(body));
    }

    /** {@code groupId} is required; the simulator polls this with {@code status=RUNNING}. */
    @GetMapping
    public PageResponse<ScenarioResponse> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) UUID groupId,
            @RequestParam(required = false) ScenarioStatus status,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        if (groupId == null) {
            throw new ValidationProblem(List.of(new FieldProblem("groupId", "REQUIRED", "groupId is required.")));
        }
        return simulator.list(currentUserId(jwt), groupId, status, limit, cursor);
    }

    @GetMapping("/{scenarioId}")
    public ScenarioResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID scenarioId) {
        return simulator.get(currentUserId(jwt), scenarioId);
    }

    /** Idempotent: stopping a scenario that already stopped or completed also returns 204. */
    @PostMapping("/{scenarioId}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stop(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID scenarioId) {
        simulator.stop(currentUserId(jwt), scenarioId);
    }

    private static UUID currentUserId(Jwt jwt) {
        // SecurityConfig has already verified that "sub" is a UUID.
        return UUID.fromString(jwt.getSubject());
    }
}

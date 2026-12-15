package com.closecircle.api.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.closecircle.api.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** SCRUM-26 (T-06): the simulator's start/stop routes, checked through the HTTP API against a real database. */
@TestPropertySource(properties = {"closecircle.simulator.enabled=true", "closecircle.invitations.lifetime=90s"})
class SimulatorIntegrationTest extends PostgresIntegrationTest {
    private static final String SCENARIOS = "/api/v1/admin/simulator/scenarios";

    @Test
    void anOwnerStartsReadsAndStopsAScenario() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser member = registerUser("Member");
        UUID groupId = createGroup(owner);
        addMember(groupId, member, "MEMBER");

        JsonNode started = body(start(owner, groupId, "DELAYED_UPDATES", List.of(member.id()), 120)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.scenarioId").isNotEmpty())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()))
                .andExpect(jsonPath("$.scenario").value("DELAYED_UPDATES"))
                .andExpect(jsonPath("$.members", hasSize(1)))
                .andExpect(jsonPath("$.members[0]").value(member.id().toString()))
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.stoppedAt").isEmpty()));
        Instant startedAt = Instant.parse(started.get("startedAt").asText());
        assertThat(Duration.between(startedAt, Instant.parse(started.get("endsAt").asText())))
                .isEqualTo(Duration.ofSeconds(120));
        String id = started.get("scenarioId").asText();

        read(owner, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.startedAt").value(started.get("startedAt").asText()));
        list(owner, groupId, "RUNNING").andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].scenarioId").value(id));

        stop(owner, id).andExpect(status().isNoContent());
        JsonNode stopped = body(read(owner, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("STOPPED"))
                .andExpect(jsonPath("$.stoppedAt").isNotEmpty()));

        // Stopping again changes nothing.
        stop(owner, id).andExpect(status().isNoContent());
        read(owner, id).andExpect(jsonPath("$.stoppedAt").value(stopped.get("stoppedAt").asText()));

        list(owner, groupId, "RUNNING").andExpect(jsonPath("$.items", hasSize(0)));
        list(owner, groupId, "STOPPED").andExpect(jsonPath("$.items[0].scenarioId").value(id));
    }

    @Test
    void onlyTheOwnerOrAnAdminCanOperateTheSimulator() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser admin = registerUser("Admin");
        TestUser member = registerUser("Member");
        TestUser outsider = registerUser("Outsider");
        UUID groupId = createGroup(owner);
        addMember(groupId, admin, "ADMIN");
        addMember(groupId, member, "MEMBER");

        String id = body(start(admin, groupId, "WALK", List.of(member.id()), 60)
                .andExpect(status().isCreated())).get("scenarioId").asText();

        // A plain member knows the group exists, but may not run scenarios in it.
        start(member, groupId, "WALK", List.of(member.id()), 60)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
        read(member, id).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
        stop(member, id).andExpect(status().isForbidden());
        list(member, groupId, null).andExpect(status().isForbidden());

        // An outsider cannot even learn that the group or the scenario exists.
        start(outsider, groupId, "WALK", List.of(member.id()), 60)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
        read(outsider, id).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SCENARIO_NOT_FOUND"));
        stop(outsider, id).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SCENARIO_NOT_FOUND"));
        list(outsider, groupId, null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
        read(owner, UUID.randomUUID().toString()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SCENARIO_NOT_FOUND"));

        // The member's attempt to stop it did nothing.
        read(owner, id).andExpect(jsonPath("$.status").value("RUNNING"));
    }

    @Test
    void onlySyntheticAccountsInTheGroupCanTakePart() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser real = registerUser("Real", "real-" + UUID.randomUUID() + "@example.com");
        TestUser stranger = registerUser("Stranger");
        UUID groupId = createGroup(owner);
        addMember(groupId, real, "MEMBER");

        start(owner, groupId, "WALK", List.of(real.id(), stranger.id(), owner.id()), 60)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors", hasSize(2)))
                .andExpect(jsonPath("$.errors[?(@.field=='members[0]')].code").value("NOT_SYNTHETIC"))
                .andExpect(jsonPath("$.errors[?(@.field=='members[1]')].code").value("NOT_A_MEMBER"));

        Integer stored = jdbc.queryForObject("SELECT count(*) FROM simulator_scenarios WHERE group_id = ?",
                Integer.class, groupId);
        assertThat(stored).isZero();
    }

    @Test
    void invalidRequestsAreRejectedFieldByField() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);

        send(owner, "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors", hasSize(4)))
                .andExpect(jsonPath("$.errors[*].code").value(org.hamcrest.Matchers.everyItem(
                        org.hamcrest.Matchers.is("REQUIRED"))));

        send(owner, """
                {"groupId":"1-2-3-4-5","scenario":"TELEPORT","members":"%s","durationSeconds":60.5,"speed":2}"""
                .formatted(owner.id()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(5)))
                .andExpect(jsonPath("$.errors[?(@.field=='groupId')].code").value("INVALID_FORMAT"))
                .andExpect(jsonPath("$.errors[?(@.field=='scenario')].code").value("INVALID"))
                .andExpect(jsonPath("$.errors[?(@.field=='members')].code").value("INVALID"))
                .andExpect(jsonPath("$.errors[?(@.field=='durationSeconds')].code").value("INVALID"))
                .andExpect(jsonPath("$.errors[?(@.field=='speed')].code").value("UNKNOWN_FIELD"));

        start(owner, groupId, "WALK", List.of(), 9).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[?(@.field=='members')].code").value("INVALID_LENGTH"))
                .andExpect(jsonPath("$.errors[?(@.field=='durationSeconds')].code").value("OUT_OF_RANGE"));
        start(owner, groupId, "WALK", List.of(owner.id(), owner.id()), 3601).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[?(@.field=='members[1]')].code").value("DUPLICATE"))
                .andExpect(jsonPath("$.errors[?(@.field=='durationSeconds')].code").value("OUT_OF_RANGE"));
        var eleven = new ArrayList<UUID>();
        for (int i = 0; i < 11; i++) {
            eleven.add(UUID.randomUUID());
        }
        start(owner, groupId, "WALK", eleven, 60).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[?(@.field=='members')].code").value("INVALID_LENGTH"));
        send(owner, "[]").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // The extremes of the duration range are accepted.
        String first = body(start(owner, groupId, "WALK", List.of(owner.id()), 10)
                .andExpect(status().isCreated())).get("scenarioId").asText();
        stop(owner, first).andExpect(status().isNoContent());
        start(owner, groupId, "WALK", List.of(owner.id()), 3600).andExpect(status().isCreated());
    }

    @Test
    void aGroupRunsOneScenarioAtATime() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        UUID otherGroup = createGroup(owner);

        String id = body(start(owner, groupId, "ZONE_CROSSING", List.of(owner.id()), 60)
                .andExpect(status().isCreated())).get("scenarioId").asText();
        start(owner, groupId, "WALK", List.of(owner.id()), 60)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SCENARIO_ALREADY_RUNNING"));
        // Another group is not affected.
        start(owner, otherGroup, "WALK", List.of(owner.id()), 60).andExpect(status().isCreated());

        stop(owner, id).andExpect(status().isNoContent());
        start(owner, groupId, "WALK", List.of(owner.id()), 60).andExpect(status().isCreated());
    }

    @Test
    void aScenarioPastItsEndIsCompletedAndCanNoLongerBeStopped() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        String id = body(start(owner, groupId, "BORDER_OSCILLATION", List.of(owner.id()), 60)
                .andExpect(status().isCreated())).get("scenarioId").asText();
        endInThePast(id);

        read(owner, id).andExpect(jsonPath("$.status").value("COMPLETED"));
        stop(owner, id).andExpect(status().isNoContent());
        read(owner, id).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.stoppedAt").isEmpty());
        list(owner, groupId, "RUNNING").andExpect(jsonPath("$.items", hasSize(0)));
        list(owner, groupId, "COMPLETED").andExpect(jsonPath("$.items[0].scenarioId").value(id));

        // A completed scenario no longer blocks a new one.
        start(owner, groupId, "WALK", List.of(owner.id()), 60).andExpect(status().isCreated());
    }

    @Test
    void theListPagesNewestFirstWithoutGapsOrRepeats() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        var started = new ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            String id = body(start(owner, groupId, "WALK", List.of(owner.id()), 60)
                    .andExpect(status().isCreated())).get("scenarioId").asText();
            stop(owner, id).andExpect(status().isNoContent());
            started.add(id);
        }

        JsonNode first = body(mvc.perform(get(SCENARIOS).param("groupId", groupId.toString()).param("limit", "2")
                .header("Authorization", owner.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2))));
        JsonNode second = body(mvc.perform(get(SCENARIOS).param("groupId", groupId.toString()).param("limit", "2")
                        .param("cursor", first.get("nextCursor").asText()).header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.nextCursor").doesNotExist()));

        var seen = new ArrayList<String>();
        first.get("items").forEach(item -> seen.add(item.get("scenarioId").asText()));
        second.get("items").forEach(item -> seen.add(item.get("scenarioId").asText()));
        assertThat(seen).containsExactlyElementsOf(started.reversed());
        assertThat(new HashSet<>(seen)).hasSize(3);
    }

    @Test
    void badParametersAndMissingTokensAreRejected() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);

        mvc.perform(get(SCENARIOS).header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("groupId"));
        mvc.perform(get(SCENARIOS).param("groupId", groupId.toString()).param("status", "PAUSED")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get(SCENARIOS + "/not-a-uuid").header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        mvc.perform(get(SCENARIOS).param("groupId", groupId.toString())).andExpect(status().isUnauthorized());
        mvc.perform(post(SCENARIOS).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deletingTheGroupDeletesItsScenarios() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        start(owner, groupId, "WALK", List.of(owner.id()), 60).andExpect(status().isCreated());

        jdbc.update("DELETE FROM groups WHERE group_id = ?", groupId);

        Integer left = jdbc.queryForObject("SELECT count(*) FROM simulator_scenarios WHERE group_id = ?",
                Integer.class, groupId);
        assertThat(left).isZero();
    }

    private ResultActions start(TestUser caller, UUID groupId, String scenario, List<UUID> members, int seconds)
            throws Exception {
        return send(caller, json.writeValueAsString(Map.of("groupId", groupId, "scenario", scenario,
                "members", members, "durationSeconds", seconds)));
    }

    private ResultActions send(TestUser caller, String body) throws Exception {
        return mvc.perform(post(SCENARIOS)
                .header("Authorization", caller.bearer()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions read(TestUser caller, String id) throws Exception {
        return mvc.perform(get(SCENARIOS + "/" + id).header("Authorization", caller.bearer()));
    }

    private ResultActions stop(TestUser caller, String id) throws Exception {
        return mvc.perform(post(SCENARIOS + "/" + id + "/stop").header("Authorization", caller.bearer()));
    }

    private ResultActions list(TestUser caller, UUID groupId, String status) throws Exception {
        var request = get(SCENARIOS).param("groupId", groupId.toString()).header("Authorization", caller.bearer());
        if (status != null) {
            request.param("status", status);
        }
        return mvc.perform(request);
    }

    /** Moves a scenario into the past, as if its duration had run out. */
    private void endInThePast(String id) {
        jdbc.update("""
                UPDATE simulator_scenarios
                SET started_at = now() - interval '2 minutes', ends_at = now() - interval '1 minute'
                WHERE scenario_id = ?
                """, UUID.fromString(id));
    }

    private UUID createGroup(TestUser user) throws Exception {
        JsonNode group = body(mvc.perform(post("/api/v1/groups")
                        .header("Authorization", user.bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Simulare"))))
                .andExpect(status().isCreated()));
        return UUID.fromString(group.get("groupId").asText());
    }

    /** Joining is SCRUM-13's accept route, which is not on this branch yet, so tests insert the membership. */
    private void addMember(UUID groupId, TestUser user, String role) {
        jdbc.update("INSERT INTO group_members (group_id, user_id, member_role) VALUES (?, ?, ?)",
                groupId, user.id(), role);
    }
}

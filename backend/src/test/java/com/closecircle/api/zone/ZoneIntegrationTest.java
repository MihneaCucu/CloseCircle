package com.closecircle.api.zone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.closecircle.api.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** SCRUM-23 (T-12) acceptance criteria, checked through the HTTP API against a real database. */
class ZoneIntegrationTest extends PostgresIntegrationTest {
    private static final String HOME = """
            {"name":"  Acasă  ","center":{"latitude":44.4268,"longitude":26.1025},"radiusM":150}""";

    // --- Criterion 1: a user can create a zone with a name, a center and a radius ---

    @Test
    void ownerCreatesAZoneWithNameCenterAndRadius() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);

        JsonNode zone = body(create(owner, groupId, HOME)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.zoneId").isNotEmpty())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()))
                .andExpect(jsonPath("$.name").value("Acasă"))
                .andExpect(jsonPath("$.center.latitude").value(44.4268))
                .andExpect(jsonPath("$.center.longitude").value(26.1025))
                .andExpect(jsonPath("$.radiusM").value(150))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.createdBy").value(owner.id().toString())));
        assertThat(Instant.parse(zone.get("createdAt").asText())).isBeforeOrEqualTo(Instant.now());

        mvc.perform(get(zones(groupId)).header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].zoneId").value(zone.get("zoneId").asText()))
                .andExpect(jsonPath("$.items[0].center.latitude").value(44.4268))
                .andExpect(jsonPath("$.items[0].createdAt").value(zone.get("createdAt").asText()))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void aZoneCanStartDisabled() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);

        create(owner, groupId, """
                {"name":"Bunicii","center":{"latitude":45,"longitude":25},"radiusM":300,"enabled":false}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.enabled").value(false));
    }

    @Test
    void adminCanCreateButAPlainMemberCannot() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser admin = registerUser("Admin");
        TestUser member = registerUser("Member");
        UUID groupId = createGroup(owner);
        addMember(groupId, admin, "ADMIN");
        addMember(groupId, member, "MEMBER");

        create(admin, groupId, HOME).andExpect(status().isCreated());
        create(member, groupId, HOME)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
    }

    @Test
    void invalidZonesAreRejectedFieldByField() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);

        create(owner, groupId, "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[*].field").value(
                        org.hamcrest.Matchers.containsInAnyOrder("name", "center", "radiusM")));

        create(owner, groupId, """
                {"name":"   ","center":{"latitude":91,"longitude":-181},"radiusM":9}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(4)))
                .andExpect(jsonPath("$.errors[?(@.field=='name')].code").value("REQUIRED"))
                .andExpect(jsonPath("$.errors[?(@.field=='center.latitude')].code").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.errors[?(@.field=='center.longitude')].code").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.errors[?(@.field=='radiusM')].code").value("OUT_OF_RANGE"));

        create(owner, groupId, """
                {"name":"A","center":{"latitude":"44","longitude":26},"radiusM":150.5,"enabled":"yes","color":"red"}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[?(@.field=='center.latitude')].code").value("INVALID"))
                .andExpect(jsonPath("$.errors[?(@.field=='radiusM')].code").value("INVALID"))
                .andExpect(jsonPath("$.errors[?(@.field=='enabled')].code").value("INVALID"))
                .andExpect(jsonPath("$.errors[?(@.field=='color')].code").value("UNKNOWN_FIELD"));

        create(owner, groupId, """
                {"name":"%s","center":{"latitude":0,"longitude":0},"radiusM":100001}""".formatted("x".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[?(@.field=='name')].code").value("INVALID_LENGTH"))
                .andExpect(jsonPath("$.errors[?(@.field=='radiusM')].code").value("OUT_OF_RANGE"));

        // The extremes of every range are accepted.
        create(owner, groupId, """
                {"name":"%s","center":{"latitude":-90,"longitude":180},"radiusM":10}""".formatted("ș".repeat(100)))
                .andExpect(status().isCreated());
        create(owner, groupId, """
                {"name":"Max","center":{"latitude":90,"longitude":-180},"radiusM":100000}""")
                .andExpect(status().isCreated());
    }

    @Test
    void errorsNeverEchoTheSubmittedCoordinates() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);

        String response = create(owner, groupId, """
                {"name":"A","center":{"latitude":123.456789,"longitude":26},"radiusM":150}""")
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("123.456789");
    }

    @Test
    void aBodyThatIsNotAnObjectIsRejected() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);

        create(owner, groupId, "[]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        create(owner, groupId, "{not json")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    // --- Criterion 2: zones can be edited and deleted ---

    @Test
    void ownerEditsOnlyTheFieldsThatAreSent() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        UUID zoneId = zoneId(create(owner, groupId, HOME));

        update(owner, groupId, zoneId, """
                {"center":{"latitude":12.3456,"longitude":-45.6789},"radiusM":500}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zoneId").value(zoneId.toString()))
                .andExpect(jsonPath("$.name").value("Acasă"))
                .andExpect(jsonPath("$.center.latitude").value(12.3456))
                .andExpect(jsonPath("$.center.longitude").value(-45.6789))
                .andExpect(jsonPath("$.radiusM").value(500))
                .andExpect(jsonPath("$.enabled").value(true));

        update(owner, groupId, zoneId, """
                {"name":" Casa nouă ","enabled":false}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Casa nouă"))
                .andExpect(jsonPath("$.radiusM").value(500))
                .andExpect(jsonPath("$.enabled").value(false));

        // The change is stored, not only returned.
        mvc.perform(get(zones(groupId)).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items[0].name").value("Casa nouă"))
                .andExpect(jsonPath("$.items[0].center.longitude").value(-45.6789))
                .andExpect(jsonPath("$.items[0].enabled").value(false));
    }

    @Test
    void anEditNeedsAtLeastOneValidField() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        UUID zoneId = zoneId(create(owner, groupId, HOME));

        update(owner, groupId, zoneId, "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        update(owner, groupId, zoneId, """
                {"name":null}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        update(owner, groupId, zoneId, """
                {"center":{"latitude":10}}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("center.longitude"))
                .andExpect(jsonPath("$.errors[0].code").value("REQUIRED"));
        update(owner, groupId, zoneId, """
                {"radiusM":5}""")
                .andExpect(status().isBadRequest());

        // Nothing was changed by the rejected requests.
        mvc.perform(get(zones(groupId)).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items[0].radiusM").value(150))
                .andExpect(jsonPath("$.items[0].center.latitude").value(44.4268));
    }

    @Test
    void ownerDeletesAZone() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        UUID zoneId = zoneId(create(owner, groupId, HOME));

        mvc.perform(delete(zone(groupId, zoneId)).header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        mvc.perform(get(zones(groupId)).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));

        mvc.perform(delete(zone(groupId, zoneId)).header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ZONE_NOT_FOUND"));
        update(owner, groupId, zoneId, """
                {"radiusM":200}""")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ZONE_NOT_FOUND"));
    }

    @Test
    void aPlainMemberCanReadButNotEditOrDelete() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser admin = registerUser("Admin");
        TestUser member = registerUser("Member");
        UUID groupId = createGroup(owner);
        addMember(groupId, admin, "ADMIN");
        addMember(groupId, member, "MEMBER");
        UUID zoneId = zoneId(create(owner, groupId, HOME));

        mvc.perform(get(zones(groupId)).header("Authorization", member.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
        update(member, groupId, zoneId, """
                {"radiusM":200}""")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
        mvc.perform(delete(zone(groupId, zoneId)).header("Authorization", member.bearer()))
                .andExpect(status().isForbidden());

        // An admin may edit and delete a zone the owner created.
        update(admin, groupId, zoneId, """
                {"radiusM":200}""")
                .andExpect(status().isOk());
        mvc.perform(delete(zone(groupId, zoneId)).header("Authorization", admin.bearer()))
                .andExpect(status().isNoContent());
    }

    // --- Criterion 3: zones belong to one group ---

    @Test
    void zonesAreListedOnlyInTheirOwnGroup() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID family = createGroup(owner);
        UUID friends = createGroup(owner);
        create(owner, family, HOME).andExpect(status().isCreated());

        mvc.perform(get(zones(friends)).header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get(zones(family)).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void aZoneCannotBeReachedThroughAnotherGroup() throws Exception {
        // The owner of group B must not change group A's zone by putting A's zone ID under B's path.
        TestUser ownerA = registerUser("OwnerA");
        TestUser ownerB = registerUser("OwnerB");
        UUID groupA = createGroup(ownerA);
        UUID groupB = createGroup(ownerB);
        UUID zoneId = zoneId(create(ownerA, groupA, HOME));

        update(ownerB, groupB, zoneId, """
                {"radiusM":999}""")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ZONE_NOT_FOUND"));
        mvc.perform(delete(zone(groupB, zoneId)).header("Authorization", ownerB.bearer()))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT radius_m FROM zones WHERE zone_id = ?", Integer.class, zoneId))
                .isEqualTo(150);
    }

    @Test
    void outsidersCannotTellWhetherAGroupExists() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser outsider = registerUser("Outsider");
        UUID groupId = createGroup(owner);
        UUID zoneId = zoneId(create(owner, groupId, HOME));

        for (UUID group : new UUID[] {groupId, UUID.randomUUID()}) {
            mvc.perform(get(zones(group)).header("Authorization", outsider.bearer()))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
            create(outsider, group, HOME)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
            update(outsider, group, zoneId, """
                    {"radiusM":200}""")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
        }
    }

    @Test
    void deletingTheGroupDeletesItsZones() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        UUID zoneId = zoneId(create(owner, groupId, HOME));

        jdbc.update("DELETE FROM groups WHERE group_id = ?", groupId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM zones WHERE zone_id = ?", Integer.class, zoneId))
                .isZero();
    }

    // --- Listing ---

    @Test
    void zonesArePagedNewestFirst() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner);
        for (String name : new String[] {"Unu", "Doi", "Trei"}) {
            create(owner, groupId, """
                    {"name":"%s","center":{"latitude":44,"longitude":26},"radiusM":100}""".formatted(name))
                    .andExpect(status().isCreated());
        }

        JsonNode first = body(mvc.perform(get(zones(groupId)).param("limit", "2")
                        .header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].name").value("Trei"))
                .andExpect(jsonPath("$.items[1].name").value("Doi"))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty()));

        mvc.perform(get(zones(groupId)).param("limit", "2").param("cursor", first.get("nextCursor").asText())
                        .header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].name").value("Unu"))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        mvc.perform(get(zones(groupId)).param("cursor", "garbage").header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
    }

    @Test
    void zoneEndpointsRequireATokenAndValidIds() throws Exception {
        UUID groupId = UUID.randomUUID();
        mvc.perform(get(zones(groupId))).andExpect(status().isUnauthorized());
        mvc.perform(post(zones(groupId)).contentType(MediaType.APPLICATION_JSON).content(HOME))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete(zone(groupId, UUID.randomUUID()))).andExpect(status().isUnauthorized());

        TestUser owner = registerUser("Owner");
        mvc.perform(get("/api/v1/groups/not-a-uuid/zones").header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest());
    }

    private UUID createGroup(TestUser user) throws Exception {
        JsonNode group = body(mvc.perform(post("/api/v1/groups").header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", "Familia"))))
                .andExpect(status().isCreated()));
        return UUID.fromString(group.get("groupId").asText());
    }

    /** There is no API for adding members yet (that's SCRUM-13), so tests insert the membership directly. */
    private void addMember(UUID groupId, TestUser user, String role) {
        jdbc.update("INSERT INTO group_members (group_id, user_id, member_role) VALUES (?, ?, ?)",
                groupId, user.id(), role);
    }

    private static String zones(UUID groupId) {
        return "/api/v1/groups/" + groupId + "/zones";
    }

    private static String zone(UUID groupId, UUID zoneId) {
        return zones(groupId) + "/" + zoneId;
    }

    private ResultActions create(TestUser user, UUID groupId, String body) throws Exception {
        return mvc.perform(post(zones(groupId)).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions update(TestUser user, UUID groupId, UUID zoneId, String body) throws Exception {
        return mvc.perform(patch(zone(groupId, zoneId)).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private UUID zoneId(ResultActions created) throws Exception {
        return UUID.fromString(body(created.andExpect(status().isCreated())).get("zoneId").asText());
    }
}

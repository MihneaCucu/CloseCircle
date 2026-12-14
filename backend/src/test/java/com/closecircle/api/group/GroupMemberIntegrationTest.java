package com.closecircle.api.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.closecircle.api.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** SCRUM-14 acceptance criteria (leave a group / remove a member), checked through the HTTP API. */
class GroupMemberIntegrationTest extends PostgresIntegrationTest {

    // --- Criterion: a member who leaves, or is removed, loses location visibility and sharing in that group ---

    @Test
    void memberWhoLeavesLosesTheGroupAndItsLocations() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser sam = registerUser("Sam");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, sam, "MEMBER");
        startSharing(owner, groupId);
        startSharing(sam, groupId);
        uploadLocation(owner, groupId).andExpect(status().isCreated());
        uploadLocation(sam, groupId).andExpect(status().isCreated());
        latest(owner, groupId).andExpect(jsonPath("$.items", hasSize(1)));

        removeMember(sam, groupId, sam.id()).andExpect(status().isNoContent());

        // Sam no longer has the group, and the owner's group shows one member.
        mvc.perform(get("/api/v1/groups").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get("/api/v1/groups").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items[0].memberCount").value(1));
        // The owner no longer sees Sam's location...
        latest(owner, groupId).andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(0)));
        // ...and Sam can neither see the group's locations nor share into it.
        latest(sam, groupId).andExpect(status().isNotFound());
        uploadLocation(sam, groupId).andExpect(status().isNotFound());
        // Sam's sharing settings and location history in this group are deleted with the membership.
        assertThat(count("SELECT count(*) FROM shares WHERE group_id = ? AND user_id = ?", groupId, sam.id())).isZero();
        assertThat(count("SELECT count(*) FROM locations WHERE group_id = ? AND user_id = ?", groupId, sam.id()))
                .isZero();
    }

    @Test
    void ownerRemovesAnAdminAndAnAdminRemovesAMember() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser admin = registerUser("Admin");
        TestUser otherAdmin = registerUser("OtherAdmin");
        TestUser member = registerUser("Member");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, admin, "ADMIN");
        addMember(groupId, otherAdmin, "ADMIN");
        addMember(groupId, member, "MEMBER");

        removeMember(owner, groupId, otherAdmin.id()).andExpect(status().isNoContent());
        removeMember(admin, groupId, member.id()).andExpect(status().isNoContent());

        assertThat(memberIds(owner, groupId)).containsExactly(owner.id().toString(), admin.id().toString());
        mvc.perform(get("/api/v1/groups").header("Authorization", member.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void adminCannotRemoveTheOwnerAndMembersCannotRemoveAnyone() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser admin = registerUser("Admin");
        TestUser member = registerUser("Member");
        TestUser otherMember = registerUser("OtherMember");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, admin, "ADMIN");
        addMember(groupId, member, "MEMBER");
        addMember(groupId, otherMember, "MEMBER");

        removeMember(admin, groupId, owner.id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
        removeMember(member, groupId, otherMember.id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
        removeMember(member, groupId, admin.id())
                .andExpect(status().isForbidden());

        assertThat(memberIds(owner, groupId)).hasSize(4);
    }

    @Test
    void outsidersGetNotFoundAndSoDoesSomeoneWhoIsNotInTheGroup() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser sam = registerUser("Sam");
        TestUser outsider = registerUser("Outsider");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, sam, "MEMBER");

        // Outsiders can't tell whether the group exists.
        removeMember(outsider, groupId, sam.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
        removeMember(outsider, UUID.randomUUID(), sam.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
        // Removing someone who isn't a member, or removing the same member twice.
        removeMember(owner, groupId, outsider.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
        removeMember(owner, groupId, sam.id()).andExpect(status().isNoContent());
        removeMember(owner, groupId, sam.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
    }

    @Test
    void removedPersonCanBeInvitedAgain() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser sam = registerUser("Sam");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, sam, "MEMBER");
        invite(owner, groupId, sam.email()).andExpect(status().isConflict()); // ALREADY_MEMBER while still in

        removeMember(owner, groupId, sam.id()).andExpect(status().isNoContent());

        invite(owner, groupId, sam.email()).andExpect(status().isCreated());
    }

    // --- The owner may leave only as the last member, and then the group is deleted ---

    @Test
    void ownerCannotLeaveWhileOtherMembersRemain() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser sam = registerUser("Sam");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, sam, "MEMBER");

        removeMember(owner, groupId, owner.id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OWNER_CANNOT_LEAVE"));

        assertThat(memberIds(owner, groupId)).containsExactly(owner.id().toString(), sam.id().toString());
    }

    @Test
    void ownerWhoIsTheLastMemberLeavesAndTheGroupIsDeleted() throws Exception {
        TestUser owner = registerUser("Owner");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        UUID groupId = createGroup(owner, "Family");
        postJsonAs(owner, "/api/v1/groups/" + groupId + "/zones",
                Map.of("name", "Home", "center", Map.of("latitude", 44.43, "longitude", 26.1), "radiusM", 150))
                .andExpect(status().isCreated());
        invite(owner, groupId, email).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/invitations").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)));

        removeMember(owner, groupId, owner.id()).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/groups").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        assertThat(count("SELECT count(*) FROM groups WHERE group_id = ?", groupId)).isZero();
        assertThat(count("SELECT count(*) FROM zones WHERE group_id = ?", groupId)).isZero();
        assertThat(count("SELECT count(*) FROM invitations WHERE group_id = ?", groupId)).isZero();
        // The pending invitation is gone from the invitee's list too.
        mvc.perform(get("/api/v1/invitations").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    // --- Member list ---

    @Test
    void anyMemberSeesEveryMemberWithTheirRoleButNoEmail() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser admin = registerUser("Admin");
        TestUser member = registerUser("Member");
        TestUser outsider = registerUser("Outsider");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, admin, "ADMIN");
        addMember(groupId, member, "MEMBER");

        mvc.perform(get("/api/v1/groups/{groupId}/members", groupId).header("Authorization", member.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                // Oldest member first: the owner created the group.
                .andExpect(jsonPath("$.items[0].userId").value(owner.id().toString()))
                .andExpect(jsonPath("$.items[0].displayName").value("Owner"))
                .andExpect(jsonPath("$.items[0].role").value("OWNER"))
                .andExpect(jsonPath("$.items[0].joinedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[1].role").value("ADMIN"))
                .andExpect(jsonPath("$.items[2].role").value("MEMBER"))
                .andExpect(jsonPath("$.items[0].email").doesNotExist())
                .andExpect(jsonPath("$.nextCursor").isEmpty());

        mvc.perform(get("/api/v1/groups/{groupId}/members", groupId).header("Authorization", outsider.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
    }

    @Test
    void memberListPagesWithoutGapsOrRepeats() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        List<String> expected = new ArrayList<>(List.of(owner.id().toString()));
        for (int i = 1; i <= 4; i++) {
            TestUser user = registerUser("Member" + i);
            addMember(groupId, user, "MEMBER");
            expected.add(user.id().toString());
        }

        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var request = get("/api/v1/groups/{groupId}/members", groupId)
                    .header("Authorization", owner.bearer()).param("limit", "2");
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            JsonNode page = body(mvc.perform(request).andExpect(status().isOk()));
            page.get("items").forEach(item -> seen.add(item.get("userId").asText()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(seen).containsExactlyElementsOf(expected);
    }

    @Test
    void memberRoutesNeedATokenAndValidIds() throws Exception {
        UUID groupId = UUID.randomUUID();
        mvc.perform(get("/api/v1/groups/{groupId}/members", groupId)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/v1/groups/{groupId}/members/{userId}", groupId, UUID.randomUUID()))
                .andExpect(status().isUnauthorized());

        TestUser owner = registerUser("Owner");
        mvc.perform(delete("/api/v1/groups/{groupId}/members/not-a-uuid", groupId)
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest());
    }

    private UUID createGroup(TestUser user, String name) throws Exception {
        JsonNode group = body(postJsonAs(user, "/api/v1/groups", Map.of("name", name))
                .andExpect(status().isCreated()));
        return UUID.fromString(group.get("groupId").asText());
    }

    /**
     * Inserts the membership directly, so a test can pick the role. Each one joins a second after the previous
     * one, so the member list's order (oldest first) is predictable.
     */
    private void addMember(UUID groupId, TestUser user, String role) {
        jdbc.update("""
                INSERT INTO group_members (group_id, user_id, member_role, joined_at)
                VALUES (?, ?, ?, (SELECT max(joined_at) + interval '1 second' FROM group_members WHERE group_id = ?))
                """, groupId, user.id(), role, groupId);
    }

    private List<String> memberIds(TestUser caller, UUID groupId) throws Exception {
        JsonNode page = body(mvc.perform(get("/api/v1/groups/{groupId}/members", groupId)
                .header("Authorization", caller.bearer())).andExpect(status().isOk()));
        List<String> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("userId").asText()));
        return ids;
    }

    private ResultActions removeMember(TestUser caller, UUID groupId, UUID userId) throws Exception {
        return mvc.perform(delete("/api/v1/groups/{groupId}/members/{userId}", groupId, userId)
                .header("Authorization", caller.bearer()));
    }

    private ResultActions invite(TestUser inviter, UUID groupId, String email) throws Exception {
        return postJsonAs(inviter, "/api/v1/groups/" + groupId + "/invitations", Map.of("email", email));
    }

    /** Turns sharing on, dated two hours back, so a point recorded a minute ago counts as shared with consent. */
    private void startSharing(TestUser user, UUID groupId) throws Exception {
        mvc.perform(put("/api/v1/groups/{groupId}/me/sharing", groupId).header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sharingEnabled\":true,\"shareLiveLocation\":true}"))
                .andExpect(status().isOk());
        jdbc.update("UPDATE shares SET updated_at = now() - interval '2 hours' WHERE group_id = ? AND user_id = ?",
                groupId, user.id());
    }

    private ResultActions uploadLocation(TestUser user, UUID groupId) throws Exception {
        String recordedAt = Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS).toString();
        return postJsonAs(user, "/api/v1/groups/" + groupId + "/locations",
                Map.of("latitude", 44.43, "longitude", 26.1, "accuracyM", 15.0, "recordedAt", recordedAt));
    }

    private ResultActions latest(TestUser user, UUID groupId) throws Exception {
        return mvc.perform(get("/api/v1/groups/{groupId}/locations/latest", groupId)
                .header("Authorization", user.bearer()));
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    private ResultActions postJsonAs(TestUser user, String path, Object body) throws Exception {
        return mvc.perform(post(path).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }
}

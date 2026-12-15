package com.closecircle.api.invitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.closecircle.api.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** SCRUM-12 and SCRUM-13 acceptance criteria, checked through the HTTP API against a real database. */
@TestPropertySource(properties = "closecircle.mail.from=noreply@example.invalid")
class InvitationIntegrationTest extends PostgresIntegrationTest {
    @MockitoBean
    private JavaMailSender mailSender;

    // --- Invitation email: link + short code, redeemed in the app ---

    @Test
    void invitationEmailCarriesACodeThatJoinsTheGroup() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        JsonNode created = body(invite(owner, groupId, email).andExpect(status().isCreated()));

        var sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, timeout(5000)).send(sent.capture());
        assertThat(sent.getValue().getTo()).containsExactly(email);
        String text = sent.getValue().getText();
        Matcher m = Pattern.compile("[A-Z2-9]{5}-[A-Z2-9]{5}").matcher(text);
        assertThat(m.find()).isTrue();
        String code = m.group();
        String deadline = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss")
                .withZone(java.time.ZoneOffset.UTC).format(Instant.parse(created.get("expiresAt").asText()));
        assertThat(text).contains("/invite?code=" + code, deadline + " UTC");

        // The code is not stored: only its hash is.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM invitations WHERE token_hash = ?", Long.class, code))
                .isZero();

        redeem(sam, code.toLowerCase().replace("-", " ")).andExpect(status().isOk())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()));
        redeem(sam, code).andExpect(status().isConflict()); // already a member / already answered
    }

    @Test
    void aCodeOnlyWorksForTheInvitedAccount() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        registerUser("Sam", email);
        TestUser kim = registerUser("Kim");
        invite(owner, groupId, email).andExpect(status().isCreated());
        var sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, timeout(5000)).send(sent.capture());
        Matcher m = Pattern.compile("[A-Z2-9]{5}-[A-Z2-9]{5}").matcher(sent.getValue().getText());
        assertThat(m.find()).isTrue();

        redeem(kim, m.group()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("INVITATION_NOT_FOUND"));
        redeem(kim, "ZZZZZ-ZZZZZ").andExpect(status().isNotFound());
        postJson("/api/v1/invitations/redeem", Map.of("code", "ZZZZZ-ZZZZZ")).andExpect(status().isUnauthorized());
        postJsonAs(kim, "/api/v1/invitations/redeem", Map.of("code", " ")).andExpect(status().isBadRequest());
    }

    @Test
    void aMailFailureDoesNotFailTheInvitation() throws Exception {
        doThrow(new MailSendException("smtp down")).when(mailSender).send(any(SimpleMailMessage.class));
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");

        invite(owner, groupId, uniqueEmail("Sam")).andExpect(status().isCreated());
        verify(mailSender, timeout(5000)).send(any(SimpleMailMessage.class));
    }

    @Test
    void theEmailLinkRedirectsToTheAppWithoutASession() throws Exception {
        mvc.perform(get("/invite").param("code", "k7m2q-9xh4t<script>"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "closecircle://invite?code=k7m2q-9xh4tscript"));
        mvc.perform(get("/invite")).andExpect(status().isBadRequest());
    }

    private ResultActions redeem(TestUser user, String code) throws Exception {
        return postJsonAs(user, "/api/v1/invitations/redeem", Map.of("code", code));
    }

    // --- Criterion 1: a member (owner/admin) can send an invitation to another user ---

    @Test
    void ownerInvitesAnotherUserByEmail() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");

        JsonNode invitation = body(invite(owner, groupId, email)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.invitationId").isNotEmpty())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.token").doesNotExist()));

        // Lasts 72 hours by default (CF-02); InvitationLifetimeTest covers a configured lifetime.
        Instant created = Instant.parse(invitation.get("createdAt").asText());
        Instant expires = Instant.parse(invitation.get("expiresAt").asText());
        assertThat(Duration.between(created, expires)).isEqualTo(Duration.ofHours(72));

        // Only a SHA-256 hash of the token is stored.
        String hash = jdbc.queryForObject("SELECT token_hash FROM invitations WHERE invitation_id = ?",
                String.class, UUID.fromString(invitation.get("invitationId").asText()));
        assertThat(hash).matches("[0-9a-f]{64}");
    }

    @Test
    void adminCanInviteButPlainMemberCannot() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser admin = registerUser("Admin");
        TestUser member = registerUser("Member");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, admin, "ADMIN");
        addMember(groupId, member, "MEMBER");

        invite(admin, groupId, uniqueEmail("Sam")).andExpect(status().isCreated());
        invite(member, groupId, uniqueEmail("Kim"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
    }

    @Test
    void outsidersCannotTellWhetherAGroupExists() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser outsider = registerUser("Outsider");
        UUID groupId = createGroup(owner, "Family");

        invite(outsider, groupId, uniqueEmail("Sam"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
        invite(outsider, UUID.randomUUID(), uniqueEmail("Sam"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
    }

    @Test
    void invitingAnExistingMemberOrTheSamePersonTwiceIsAConflict() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser member = registerUser("Member");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, member, "MEMBER");

        invite(owner, groupId, member.email().toUpperCase())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));

        String email = uniqueEmail("Sam");
        invite(owner, groupId, email).andExpect(status().isCreated());
        invite(owner, groupId, email.toUpperCase())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_ALREADY_PENDING"));
    }

    @Test
    void databaseItselfAllowsOnlyOnePendingInvitationPerEmail() throws Exception {
        // Bypasses the service on purpose: migration V4's index must stop duplicates even if two requests race.
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String insert = "INSERT INTO invitations (group_id, invited_by, invitee_email, token_hash, expires_at) "
                + "VALUES (?, ?, ?, ?, now() + interval '7 days')";
        jdbc.update(insert, groupId, owner.id(), "sam@example.invalid", UUID.randomUUID().toString());

        assertThatThrownBy(() -> jdbc.update(insert, groupId, owner.id(), "SAM@example.invalid",
                UUID.randomUUID().toString()))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("invitations_one_pending_per_email");
    }

    @Test
    void invalidEmailIsRejected() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");

        invite(owner, groupId, "not-an-email")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("email"));
    }

    // --- Criterion 2: the invitation is PENDING until answered ---

    @Test
    void ownerSeesTheInvitationAsPending() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        invite(owner, groupId, email).andExpect(status().isCreated());

        mvc.perform(get("/api/v1/groups/{groupId}/invitations", groupId).header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].email").value(email))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].token").doesNotExist());
    }

    @Test
    void expiredInvitationIsReportedAsExpiredAndCanBeReplaced() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        UUID first = invitationId(invite(owner, groupId, email));
        jdbc.update("UPDATE invitations SET created_at = now() - interval '8 days', "
                + "expires_at = now() - interval '1 day' WHERE invitation_id = ?", first);

        mvc.perform(get("/api/v1/groups/{groupId}/invitations", groupId).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items[0].status").value("EXPIRED"));
        mvc.perform(get("/api/v1/invitations").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));

        // A new invitation is allowed; the old row is now stored as EXPIRED.
        invite(owner, groupId, email).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT status FROM invitations WHERE invitation_id = ?", String.class, first))
                .isEqualTo("EXPIRED");
    }

    @Test
    void plainMemberCannotListTheGroupsInvitations() throws Exception {
        TestUser owner = registerUser("Owner");
        TestUser member = registerUser("Member");
        UUID groupId = createGroup(owner, "Family");
        addMember(groupId, member, "MEMBER");

        mvc.perform(get("/api/v1/groups/{groupId}/invitations", groupId).header("Authorization", member.bearer()))
                .andExpect(status().isForbidden());
    }

    // --- Criterion 3: the invitee receives the invitation and can view it ---

    @Test
    void inviteeSeesTheInvitationWithGroupAndInviter() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Weekend crew");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        TestUser someoneElse = registerUser("Kim");
        // Invited with different letter case than the account email.
        UUID invitationId = invitationId(invite(owner, groupId, email.toUpperCase()));

        mvc.perform(get("/api/v1/invitations").header("Authorization", sam.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].invitationId").value(invitationId.toString()))
                .andExpect(jsonPath("$.items[0].groupId").value(groupId.toString()))
                .andExpect(jsonPath("$.items[0].groupName").value("Weekend crew"))
                .andExpect(jsonPath("$.items[0].invitedBy.userId").value(owner.id().toString()))
                .andExpect(jsonPath("$.items[0].invitedBy.displayName").value("Owner"))
                .andExpect(jsonPath("$.items[0].invitedBy.email").doesNotExist())
                .andExpect(jsonPath("$.items[0].status").value("PENDING"));

        mvc.perform(get("/api/v1/invitations").header("Authorization", someoneElse.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void personInvitedBeforeRegisteringSeesItAfterRegistering() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        invite(owner, groupId, email).andExpect(status().isCreated());

        TestUser sam = registerUser("Sam", email);
        mvc.perform(get("/api/v1/invitations").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void invitationEndpointsRequireAToken() throws Exception {
        mvc.perform(get("/api/v1/invitations")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/groups/{groupId}/invitations", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"a@example.invalid\"}"))
                .andExpect(status().isUnauthorized());
    }

    // --- SCRUM-13, criterion 1: accepting makes the invitee a member of the group ---

    @Test
    void acceptingJoinsTheGroupAsAMember() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        // Invited with different letter case than the account email.
        UUID invitationId = invitationId(invite(owner, groupId, email.toUpperCase()));

        JsonNode membership = body(answer(sam, invitationId, "accept")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()))
                .andExpect(jsonPath("$.userId").value(sam.id().toString()))
                .andExpect(jsonPath("$.role").value("MEMBER")));

        // The group is now in Sam's list, with both members counted.
        mvc.perform(get("/api/v1/groups").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].groupId").value(groupId.toString()))
                .andExpect(jsonPath("$.items[0].myRole").value("MEMBER"))
                .andExpect(jsonPath("$.items[0].memberCount").value(2));
        // The owner sees it as ACCEPTED, and it no longer waits for Sam.
        mvc.perform(get("/api/v1/groups/{groupId}/invitations", groupId).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items[0].status").value("ACCEPTED"));
        mvc.perform(get("/api/v1/invitations").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));

        Instant acceptedAt = jdbc.queryForObject("SELECT accepted_at FROM invitations WHERE invitation_id = ?",
                OffsetDateTime.class, invitationId).toInstant();
        assertThat(acceptedAt).isEqualTo(Instant.parse(membership.get("joinedAt").asText()));
        // Joining does not share Sam's location: there are no sharing settings until Sam turns sharing on.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shares WHERE group_id = ? AND user_id = ?",
                Long.class, groupId, sam.id())).isZero();
    }

    @Test
    void acceptingWhenAlreadyAMemberIsAConflictAndChangesNothing() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        UUID invitationId = invitationId(invite(owner, groupId, email));
        addMember(groupId, sam, "ADMIN"); // joined some other way after being invited

        answer(sam, invitationId, "accept")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));
        assertThat(jdbc.queryForObject("SELECT status FROM invitations WHERE invitation_id = ?", String.class,
                invitationId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT member_role FROM group_members WHERE group_id = ? AND user_id = ?",
                String.class, groupId, sam.id())).isEqualTo("ADMIN");
    }

    // --- SCRUM-13, criterion 2: declining closes the invitation and the invitee is not added ---

    @Test
    void decliningClosesTheInvitationWithoutJoining() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        UUID invitationId = invitationId(invite(owner, groupId, email));

        answer(sam, invitationId, "decline").andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/groups").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get("/api/v1/groups/{groupId}/invitations", groupId).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items[0].status").value("DECLINED"));
        mvc.perform(get("/api/v1/invitations").header("Authorization", sam.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        assertThat(jdbc.queryForObject("SELECT accepted_at FROM invitations WHERE invitation_id = ?",
                OffsetDateTime.class, invitationId)).isNull();

        // Declined is closed, not pending, so the group may invite Sam again.
        invite(owner, groupId, email).andExpect(status().isCreated());
    }

    // --- SCRUM-13: who can answer, and when ---

    @Test
    void onlyTheInviteeCanAnswer() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        registerUser("Sam", email);
        TestUser kim = registerUser("Kim");
        UUID invitationId = invitationId(invite(owner, groupId, email));

        // Someone else's invitation looks exactly like one that doesn't exist.
        for (TestUser notInvited : new TestUser[] {kim, owner}) {
            for (String action : new String[] {"accept", "decline"}) {
                answer(notInvited, invitationId, action)
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("INVITATION_NOT_FOUND"));
            }
        }
        answer(kim, UUID.randomUUID(), "accept")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVITATION_NOT_FOUND"));

        assertThat(jdbc.queryForObject("SELECT status FROM invitations WHERE invitation_id = ?", String.class,
                invitationId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM group_members WHERE group_id = ?", Long.class,
                groupId)).isEqualTo(1);
    }

    @Test
    void anInvitationCanBeAnsweredOnlyOnce() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String samEmail = uniqueEmail("Sam");
        String kimEmail = uniqueEmail("Kim");
        TestUser sam = registerUser("Sam", samEmail);
        TestUser kim = registerUser("Kim", kimEmail);
        UUID accepted = invitationId(invite(owner, groupId, samEmail));
        UUID declined = invitationId(invite(owner, groupId, kimEmail));

        answer(sam, accepted, "accept").andExpect(status().isOk());
        answer(kim, declined, "decline").andExpect(status().isNoContent());

        for (String action : new String[] {"accept", "decline"}) {
            answer(sam, accepted, action)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
            answer(kim, declined, action)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
        }
        mvc.perform(get("/api/v1/groups").header("Authorization", kim.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void expiredInvitationCannotBeAnswered() throws Exception {
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        String email = uniqueEmail("Sam");
        TestUser sam = registerUser("Sam", email);
        UUID invitationId = invitationId(invite(owner, groupId, email));
        jdbc.update("UPDATE invitations SET created_at = now() - interval '8 days', "
                + "expires_at = now() - interval '1 day' WHERE invitation_id = ?", invitationId);

        for (String action : new String[] {"accept", "decline"}) {
            answer(sam, invitationId, action)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("INVITATION_EXPIRED"));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM group_members WHERE group_id = ? AND user_id = ?",
                Long.class, groupId, sam.id())).isZero();
    }

    @Test
    void answeringNeedsATokenAndAValidId() throws Exception {
        mvc.perform(post("/api/v1/invitations/{id}/accept", UUID.randomUUID())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/invitations/{id}/decline", UUID.randomUUID())).andExpect(status().isUnauthorized());

        TestUser sam = registerUser("Sam");
        mvc.perform(post("/api/v1/invitations/not-a-uuid/accept").header("Authorization", sam.bearer()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void databaseAcceptsDeclinedAsAStatus() throws Exception {
        // Migration V7 must allow DECLINED; anything outside the list is still refused.
        TestUser owner = registerUser("Owner");
        UUID groupId = createGroup(owner, "Family");
        UUID invitationId = invitationId(invite(owner, groupId, uniqueEmail("Sam")));

        jdbc.update("UPDATE invitations SET status = 'DECLINED' WHERE invitation_id = ?", invitationId);
        assertThatThrownBy(() -> jdbc.update("UPDATE invitations SET status = 'IGNORED' WHERE invitation_id = ?",
                invitationId))
                .hasMessageContaining("invitations_status_ck");
    }

    private ResultActions answer(TestUser user, UUID invitationId, String action) throws Exception {
        return mvc.perform(post("/api/v1/invitations/{invitationId}/{action}", invitationId, action)
                .header("Authorization", user.bearer()));
    }

    private UUID createGroup(TestUser user, String name) throws Exception {
        JsonNode group = body(postJsonAs(user, "/api/v1/groups", Map.of("name", name))
                .andExpect(status().isCreated()));
        return UUID.fromString(group.get("groupId").asText());
    }

    /** Inserts the membership directly, so a test can pick the role (accepting an invitation always gives MEMBER). */
    private void addMember(UUID groupId, TestUser user, String role) {
        jdbc.update("INSERT INTO group_members (group_id, user_id, member_role) VALUES (?, ?, ?)",
                groupId, user.id(), role);
    }

    private ResultActions invite(TestUser inviter, UUID groupId, String email) throws Exception {
        return postJsonAs(inviter, "/api/v1/groups/" + groupId + "/invitations", Map.of("email", email));
    }

    private UUID invitationId(ResultActions created) throws Exception {
        return UUID.fromString(body(created.andExpect(status().isCreated())).get("invitationId").asText());
    }

    private ResultActions postJsonAs(TestUser user, String path, Object body) throws Exception {
        return mvc.perform(post(path).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }
}

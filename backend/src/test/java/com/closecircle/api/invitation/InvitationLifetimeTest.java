package com.closecircle.api.invitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import com.closecircle.api.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

/**
 * The invitation lifetime is a setting (SCRUM-26), so a local simulation can let invitations expire in minutes
 * (SE-07). Same properties as SimulatorIntegrationTest, so both share one application context.
 */
@TestPropertySource(properties = {"closecircle.simulator.enabled=true", "closecircle.invitations.lifetime=90s"})
class InvitationLifetimeTest extends PostgresIntegrationTest {

    @Test
    void invitationsLastTheConfiguredLifetime() throws Exception {
        TestUser owner = registerUser("Owner");
        JsonNode group = body(mvc.perform(post("/api/v1/groups").header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", "Familia"))))
                .andExpect(status().isCreated()));

        JsonNode invitation = body(mvc.perform(post("/api/v1/groups/" + group.get("groupId").asText() + "/invitations")
                        .header("Authorization", owner.bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", uniqueEmail("Sam")))))
                .andExpect(status().isCreated()));

        Instant created = Instant.parse(invitation.get("createdAt").asText());
        Instant expires = Instant.parse(invitation.get("expiresAt").asText());
        assertThat(Duration.between(created, expires)).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void aLifetimeThatIsNotPositiveIsRefusedAtStartup() {
        assertThatThrownBy(() -> new InvitationService(null, null, null, null, null, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvitationService(null, null, null, null, null, Duration.ofMinutes(-5)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

package com.closecircle.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import com.closecircle.api.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** SCRUM-24 (T-13) acceptance criteria, checked through the HTTP API against a real database. */
class ZoneNotificationIntegrationTest extends PostgresIntegrationTest {
    private static final double HOME_LAT = 44.4268;
    private static final double HOME_LON = 26.1025;
    /** About 1.5 km north of home: well outside its 150 m radius. */
    private static final double AWAY_LAT = 44.44;

    private TestUser owner;
    private TestUser ana;
    private TestUser mihai;
    private UUID groupId;
    private UUID zoneId;
    private Instant start;
    private int minute;

    @BeforeEach
    void familyWithAHomeZone() throws Exception {
        owner = registerUser("Owner");
        ana = registerUser("Ana");
        mihai = registerUser("Mihai");
        groupId = createGroup(owner);
        addMember(groupId, ana);
        addMember(groupId, mihai);
        zoneId = createZone(owner, groupId, "Acasă");
        startSharing(ana, groupId);
        start = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        minute = 0;
    }

    // --- Criterion 1: a notification is sent when a member enters the zone ---

    @Test
    void enteringTheZoneNotifiesTheOtherMembers() throws Exception {
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);           // baseline: outside, nobody is told
        assertThat(notificationsOf(owner)).isEmpty();

        Instant firstInside = upload(ana, HOME_LAT, HOME_LON);
        assertThat(notificationsOf(owner)).isEmpty(); // one point is not enough
        upload(ana, HOME_LAT + 0.0005, HOME_LON);     // about 55 m from the center, still inside

        for (TestUser recipient : new TestUser[] {owner, mihai}) {
            JsonNode items = notificationsOf(recipient);
            assertThat(items).hasSize(1);
            JsonNode n = items.get(0);
            assertThat(n.get("type").asText()).isEqualTo("ZONE_ENTRY");
            assertThat(n.get("groupId").asText()).isEqualTo(groupId.toString());
            assertThat(n.get("readAt").isNull()).isTrue();
            // Criterion 3: the member, the zone and the time of the event.
            assertThat(n.at("/data/memberId").asText()).isEqualTo(ana.id().toString());
            assertThat(n.at("/data/displayName").asText()).isEqualTo("Ana");
            assertThat(n.at("/data/zoneId").asText()).isEqualTo(zoneId.toString());
            assertThat(n.at("/data/zoneName").asText()).isEqualTo("Acasă");
            assertThat(Instant.parse(n.at("/data/eventAt").asText())).isEqualTo(firstInside);
            // Never any coordinates.
            assertThat(n.toString()).doesNotContain("44.42").doesNotContain("latitude");
        }
        // The member who moved is not notified about themself.
        assertThat(notificationsOf(ana)).isEmpty();
    }

    // --- Criterion 2: a notification is sent when a member leaves the zone ---

    @Test
    void leavingTheZoneNotifiesTheOtherMembers() throws Exception {
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);           // baseline: inside
        Instant firstOutside = upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);

        JsonNode items = notificationsOf(owner);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("type").asText()).isEqualTo("ZONE_EXIT");
        assertThat(items.get(0).at("/data/displayName").asText()).isEqualTo("Ana");
        assertThat(items.get(0).at("/data/zoneName").asText()).isEqualTo("Acasă");
        assertThat(Instant.parse(items.get(0).at("/data/eventAt").asText())).isEqualTo(firstOutside);
    }

    @Test
    void aDayOutAndBackGivesAnExitThenAnEntry() throws Exception {
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);

        JsonNode items = notificationsOf(owner);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("type").asText()).isEqualTo("ZONE_ENTRY"); // newest first
        assertThat(items.get(1).get("type").asText()).isEqualTo("ZONE_EXIT");
    }

    // --- No false or repeated notifications ---

    @Test
    void goingBackAndForthAtTheBorderNotifiesNobody() throws Exception {
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        for (int i = 0; i < 3; i++) {
            upload(ana, HOME_LAT, HOME_LON);
            upload(ana, AWAY_LAT, HOME_LON);
        }
        assertThat(notificationsOf(owner)).isEmpty();
    }

    @Test
    void imprecisePointsAreIgnored() throws Exception {
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON, 800.0, null);
        upload(ana, HOME_LAT, HOME_LON, 800.0, null);
        assertThat(notificationsOf(owner)).isEmpty();
        // Exactly 500 m is still accepted.
        upload(ana, HOME_LAT, HOME_LON, 500.0, null);
        upload(ana, HOME_LAT, HOME_LON, 20.0, null);
        assertThat(notificationsOf(owner)).hasSize(1);
    }

    @Test
    void aRetriedUploadDoesNotNotifyTwice() throws Exception {
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        UUID key = UUID.randomUUID();
        Instant at = next();
        postLocation(ana, HOME_LAT, HOME_LON, null, at, key).andExpect(status().isCreated());
        postLocation(ana, HOME_LAT, HOME_LON, null, at, key).andExpect(status().isOk());
        assertThat(notificationsOf(owner)).hasSize(1);
    }

    @Test
    void theDatabaseStoresAnEventOnlyOncePerRecipient() {
        String insert = "INSERT INTO notifications (group_id, recipient_user_id, notification_type, payload, dedupe_key) "
                + "VALUES (?, ?, 'ZONE_ENTRY', '{}'::jsonb, 'same-key') ON CONFLICT DO NOTHING";
        jdbc.update(insert, groupId, owner.id());
        jdbc.update(insert, groupId, owner.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE recipient_user_id = ?",
                Integer.class, owner.id())).isEqualTo(1);
    }

    @Test
    void aDisabledZoneDoesNotNotify() throws Exception {
        patchZone(owner, "{\"enabled\":false}");
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        assertThat(notificationsOf(owner)).isEmpty();
    }

    @Test
    void movingAZoneOntoSomeoneDoesNotAnnounceAnArrival() throws Exception {
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);           // baseline: outside the old circle
        patchZone(owner, "{\"center\":{\"latitude\":" + AWAY_LAT + ",\"longitude\":" + HOME_LON + "}}");
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);           // new baseline: inside the moved circle
        assertThat(notificationsOf(owner)).isEmpty();

        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        assertThat(notificationsOf(owner)).hasSize(1);
        assertThat(notificationsOf(owner).get(0).get("type").asText()).isEqualTo("ZONE_EXIT");
    }

    @Test
    void eachZoneIsTrackedOnItsOwn() throws Exception {
        UUID work = createZone(owner, groupId, "Birou", AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);

        JsonNode items = notificationsOf(owner);
        assertThat(items).hasSize(2);
        assertThat(items.findValuesAsText("type")).containsExactlyInAnyOrder("ZONE_EXIT", "ZONE_ENTRY");
        assertThat(items.findValuesAsText("zoneId")).containsExactlyInAnyOrder(zoneId.toString(), work.toString());
    }

    @Test
    void membersOfOtherGroupsAreNotNotified() throws Exception {
        TestUser stranger = registerUser("Stranger");
        createGroup(stranger);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        assertThat(notificationsOf(stranger)).isEmpty();
    }

    // --- Reading and marking notifications ---

    @Test
    void aNotificationCanBeMarkedRead() throws Exception {
        enterHome();
        String id = notificationsOf(owner).get(0).get("notificationId").asText();

        JsonNode read = body(markRead(owner, id, "{\"read\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notificationId").value(id)));
        Instant readAt = Instant.parse(read.get("readAt").asText());

        // Marking it again keeps the first time.
        markRead(owner, id, "{\"read\":true}").andExpect(jsonPath("$.readAt").value(readAt.toString()));

        mvc.perform(get("/api/v1/notifications").param("unreadOnly", "true").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get("/api/v1/notifications").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)));
        // Mihai's copy is separate and still unread.
        mvc.perform(get("/api/v1/notifications").param("unreadOnly", "true").header("Authorization", mihai.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void onlyTheRecipientCanMarkANotification() throws Exception {
        enterHome();
        String id = notificationsOf(owner).get(0).get("notificationId").asText();

        markRead(mihai, id, "{\"read\":true}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        markRead(owner, UUID.randomUUID().toString(), "{\"read\":true}").andExpect(status().isNotFound());
    }

    @Test
    void onlyReadTrueIsAccepted() throws Exception {
        enterHome();
        String id = notificationsOf(owner).get(0).get("notificationId").asText();

        for (String bad : new String[] {"{\"read\":false}", "{}", "{\"read\":\"true\"}", "{\"read\":true,\"x\":1}", "[]"}) {
            markRead(owner, id, bad)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
    }

    @Test
    void notificationsArePagedNewestFirst() throws Exception {
        enterHome();
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);

        JsonNode first = body(mvc.perform(get("/api/v1/notifications").param("limit", "2")
                        .header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].type").value("ZONE_ENTRY"))
                .andExpect(jsonPath("$.items[1].type").value("ZONE_EXIT"))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty()));
        mvc.perform(get("/api/v1/notifications").param("limit", "2").param("cursor", first.get("nextCursor").asText())
                        .header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].type").value("ZONE_ENTRY"));
    }

    @Test
    void notificationRoutesRequireAToken() throws Exception {
        mvc.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/v1/notifications/{id}", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"read\":true}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/notifications").param("unreadOnly", "maybe").header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest());
    }

    // --- helpers ---

    private void enterHome() throws Exception {
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        assertThat(notificationsOf(owner)).hasSize(1);
    }

    /** Each point is recorded one minute after the previous one, all within the last hour. */
    private Instant next() {
        return start.plus(++minute, ChronoUnit.MINUTES);
    }

    private Instant upload(TestUser user, double lat, double lon) throws Exception {
        return upload(user, lat, lon, 15.0, null);
    }

    private Instant upload(TestUser user, double lat, double lon, Double accuracy, UUID key) throws Exception {
        Instant at = next();
        postLocation(user, lat, lon, accuracy, at, key).andExpect(status().isCreated());
        return at;
    }

    private ResultActions postLocation(TestUser user, double lat, double lon, Double accuracy, Instant at, UUID key)
            throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("latitude", lat);
        body.put("longitude", lon);
        body.put("accuracyM", accuracy);
        body.put("recordedAt", at.toString());
        var request = post("/api/v1/groups/{groupId}/locations", groupId).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        if (key != null) {
            request.header("Idempotency-Key", key.toString());
        }
        return mvc.perform(request);
    }

    private JsonNode notificationsOf(TestUser user) throws Exception {
        return body(mvc.perform(get("/api/v1/notifications").header("Authorization", user.bearer()))
                .andExpect(status().isOk())).get("items");
    }

    private ResultActions markRead(TestUser user, String id, String body) throws Exception {
        return mvc.perform(patch("/api/v1/notifications/" + id).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void patchZone(TestUser user, String body) throws Exception {
        mvc.perform(patch("/api/v1/groups/{g}/zones/{z}", groupId, zoneId).header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    /** Sharing is turned on, then dated an hour back, so the test can upload points with times in the last hour. */
    private void startSharing(TestUser user, UUID group) throws Exception {
        mvc.perform(put("/api/v1/groups/{g}/me/sharing", group).header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sharingEnabled\":true,\"shareLiveLocation\":true}"))
                .andExpect(status().isOk());
        jdbc.update("UPDATE shares SET updated_at = now() - interval '2 hours' WHERE group_id = ? AND user_id = ?",
                group, user.id());
    }

    private UUID createGroup(TestUser user) throws Exception {
        JsonNode group = body(mvc.perform(post("/api/v1/groups").header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", "Familia"))))
                .andExpect(status().isCreated()));
        return UUID.fromString(group.get("groupId").asText());
    }

    private UUID createZone(TestUser user, UUID group, String name) throws Exception {
        return createZone(user, group, name, HOME_LAT, HOME_LON);
    }

    private UUID createZone(TestUser user, UUID group, String name, double lat, double lon) throws Exception {
        String zone = """
                {"name":"%s","center":{"latitude":%s,"longitude":%s},"radiusM":150}""".formatted(name, lat, lon);
        JsonNode created = body(mvc.perform(post("/api/v1/groups/{g}/zones", group).header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(zone))
                .andExpect(status().isCreated()));
        return UUID.fromString(created.get("zoneId").asText());
    }

    /** There is no API for adding members yet (that's SCRUM-13), so tests insert the membership directly. */
    private void addMember(UUID group, TestUser user) {
        jdbc.update("INSERT INTO group_members (group_id, user_id, member_role) VALUES (?, ?, 'MEMBER')",
                group, user.id());
    }
}

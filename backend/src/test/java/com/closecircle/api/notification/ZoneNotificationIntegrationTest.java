package com.closecircle.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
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
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** SCRUM-24 (T-13) acceptance criteria, checked through the HTTP API against a real database. */
class ZoneNotificationIntegrationTest extends PostgresIntegrationTest {
    @MockitoBean
    private FirebaseMessaging fcm;

    private static final String OWNER_TOKEN = "owner-device-token-0123456789";

    // --- Push (FCM): sent after the notification is stored, only to registered devices ---

    @Test
    void enteringTheZonePushesToRegisteredDevicesOnly() throws Exception {
        registerDevice(owner, OWNER_TOKEN); // Mihai has no device registered
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);

        var sent = ArgumentCaptor.forClass(Message.class);
        verify(fcm, timeout(5000)).send(sent.capture());
        assertThat(sent.getAllValues()).hasSize(1);
        assertThat(sent.getValue()).extracting("token").isEqualTo(OWNER_TOKEN);
        assertThat(sent.getValue()).extracting("data").asString()
                .contains(notificationsOf(owner).get(0).get("notificationId").asText())
                .contains("Ana a ajuns la Acasă");
    }

    @Test
    void aDeadTokenIsForgottenAndAFailingSendDoesNotBreakTheUpload() throws Exception {
        registerDevice(owner, OWNER_TOKEN);
        registerDevice(mihai, "mihai-device-token-0123456789");
        FirebaseMessagingException dead = mock(FirebaseMessagingException.class);
        when(dead.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNREGISTERED);
        FirebaseMessagingException other = mock(FirebaseMessagingException.class);
        when(other.getMessagingErrorCode()).thenReturn(MessagingErrorCode.INTERNAL);
        when(fcm.send(any(Message.class))).thenThrow(dead).thenThrow(other);

        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);

        verify(fcm, timeout(5000).times(2)).send(any(Message.class));
        await().atMost(5, SECONDS).untilAsserted(() -> assertThat(
                jdbc.queryForObject("SELECT count(*) FROM device_tokens WHERE user_id IN (?, ?)", Long.class, owner.id(), mihai.id())).isEqualTo(1));
        assertThat(notificationsOf(owner)).hasSize(1); // stored regardless
    }

    @Test
    void deviceTokensAreRegisteredPerCallerAndCanBeRemoved() throws Exception {
        registerDevice(owner, OWNER_TOKEN);
        registerDevice(owner, OWNER_TOKEN); // idempotent
        registerDevice(mihai, OWNER_TOKEN); // the phone changed hands: the token moves
        assertThat(jdbc.queryForObject("SELECT user_id FROM device_tokens WHERE fcm_token = ?", UUID.class,
                OWNER_TOKEN)).isEqualTo(mihai.id());

        // Someone else cannot remove it; the holder can, and removing twice is fine.
        unregisterDevice(owner, OWNER_TOKEN);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM device_tokens WHERE user_id IN (?, ?)", Long.class, owner.id(), mihai.id())).isEqualTo(1);
        unregisterDevice(mihai, OWNER_TOKEN);
        unregisterDevice(mihai, OWNER_TOKEN);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM device_tokens WHERE user_id IN (?, ?)", Long.class, owner.id(), mihai.id())).isZero();

        mvc.perform(post("/api/v1/devices").contentType(MediaType.APPLICATION_JSON).content("{\"fcmToken\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/devices").header("Authorization", owner.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"fcmToken\":\"short\"}"))
                .andExpect(status().isBadRequest());
    }

    private void registerDevice(TestUser user, String token) throws Exception {
        mvc.perform(post("/api/v1/devices").header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"fcmToken\":\"" + token + "\"}"))
                .andExpect(status().isNoContent());
    }

    private void unregisterDevice(TestUser user, String token) throws Exception {
        mvc.perform(post("/api/v1/devices/unregister").header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("{\"fcmToken\":\"" + token + "\"}"))
                .andExpect(status().isNoContent());
    }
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

    // --- T-16: delayed notifications and the order of events ---

    @Test
    void anEventUploadedOnTimeIsNotDelayed() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        uploadAt(ana, AWAY_LAT, HOME_LON, now.minusSeconds(40));
        uploadAt(ana, AWAY_LAT, HOME_LON, now.minusSeconds(30));
        uploadAt(ana, HOME_LAT, HOME_LON, now.minusSeconds(20));
        uploadAt(ana, HOME_LAT, HOME_LON, now.minusSeconds(10));

        JsonNode n = notificationsOf(owner).get(0);
        assertThat(n.at("/data/delayed").asBoolean(true)).isFalse();
        assertThat(Instant.parse(n.at("/data/eventAt").asText())).isEqualTo(now.minusSeconds(20));
    }

    @Test
    void anEventUploadedLateIsMarkedDelayedAndKeepsItsRealTime() throws Exception {
        // The phone was offline: points recorded about 55 minutes ago arrive only now.
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        Instant firstInside = upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);

        JsonNode n = notificationsOf(owner).get(0);
        assertThat(n.at("/data/delayed").asBoolean(false)).isTrue();
        Instant eventAt = Instant.parse(n.at("/data/eventAt").asText());
        Instant createdAt = Instant.parse(n.get("createdAt").asText());
        assertThat(eventAt).isEqualTo(firstInside);
        assertThat(createdAt).isAfter(eventAt.plus(NotificationService.DELAYED_AFTER));
    }

    @Test
    void aLateEventIsListedWhereItHappenedNotOnTop() throws Exception {
        startSharing(mihai, groupId);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        // Mihai arrives home now and is uploaded at once.
        uploadAt(mihai, AWAY_LAT, HOME_LON, now.minusSeconds(40));
        uploadAt(mihai, AWAY_LAT, HOME_LON, now.minusSeconds(30));
        uploadAt(mihai, HOME_LAT, HOME_LON, now.minusSeconds(20));
        uploadAt(mihai, HOME_LAT, HOME_LON, now.minusSeconds(10));
        // Ana arrived about 55 minutes ago, but her phone uploads only after Mihai's.
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, AWAY_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);

        JsonNode items = notificationsOf(owner);
        assertThat(items.findValuesAsText("displayName")).containsExactly("Mihai", "Ana");
        assertThat(items.get(1).at("/data/delayed").asBoolean()).isTrue();
        // The late one was created last, yet it is listed by when it happened.
        assertThat(Instant.parse(items.get(1).get("createdAt").asText()))
                .isAfter(Instant.parse(items.get(0).get("createdAt").asText()));
    }

    @Test
    void leavingOneZoneIntoAnotherKeepsExitBeforeEntry() throws Exception {
        // A second zone about 330 m north of home: one point can leave home and enter it.
        double schoolLat = HOME_LAT + 0.003;
        UUID school = createZone(owner, groupId, "Școala", schoolLat, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        upload(ana, HOME_LAT, HOME_LON);
        Instant moved = upload(ana, schoolLat, HOME_LON);
        upload(ana, schoolLat, HOME_LON);

        JsonNode items = notificationsOf(owner);
        assertThat(items).hasSize(2);
        // Same event time, newest first: the entry into school above the exit from home.
        assertThat(items.get(0).get("type").asText()).isEqualTo("ZONE_ENTRY");
        assertThat(items.get(0).at("/data/zoneId").asText()).isEqualTo(school.toString());
        assertThat(items.get(1).get("type").asText()).isEqualTo("ZONE_EXIT");
        assertThat(items.get(1).at("/data/zoneId").asText()).isEqualTo(zoneId.toString());
        assertThat(items.findValuesAsText("eventAt")).containsOnly(moved.toString());

        // Paging one at a time keeps the same order.
        JsonNode first = body(mvc.perform(get("/api/v1/notifications").param("limit", "1")
                .header("Authorization", owner.bearer())));
        assertThat(first.at("/items/0/type").asText()).isEqualTo("ZONE_ENTRY");
        mvc.perform(get("/api/v1/notifications").param("limit", "1").param("cursor", first.get("nextCursor").asText())
                        .header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.items[0].type").value("ZONE_EXIT"))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void aCursorFromAnotherListIsRejected() throws Exception {
        mvc.perform(get("/api/v1/notifications").param("cursor", "garbage").header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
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

    /** A point recorded at an exact time, for scenarios that mix recent and late uploads. */
    private void uploadAt(TestUser user, double lat, double lon, Instant at) throws Exception {
        postLocation(user, lat, lon, 15.0, at, null).andExpect(status().isCreated());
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

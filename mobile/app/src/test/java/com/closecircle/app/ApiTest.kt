package com.closecircle.app

import com.closecircle.app.data.api.ApiClient
import com.closecircle.app.data.api.ApiException
import com.closecircle.app.data.api.HttpCloseCircleApi
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ApiTest {
    private lateinit var server: MockWebServer
    private var token: String? = "t0ken"
    private lateinit var api: HttpCloseCircleApi

    @Before
    fun start() {
        server = MockWebServer().also { it.start() }
        api = HttpCloseCircleApi(ApiClient(server.url("/").toString(), token = { token }))
    }

    @After
    fun stop() = server.shutdown()

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private val sharing = """{"groupId":"g1","userId":"u1","sharingEnabled":true,"shareLiveLocation":true,"expiresAt":"2026-11-16T10:00:00Z","updatedAt":"2026-11-16T09:00:00Z"}"""

    @Test
    fun registerAndLoginSendCredentialsAndDecodeTheToken() = runBlocking {
        val auth = """{"accessToken":"abc","tokenType":"Bearer","expiresAt":"2026-11-16T10:00:00Z","user":{"userId":"u1","email":"a@b.ro","displayName":"Ana","createdAt":"2026-11-16T09:00:00Z"}}"""
        server.enqueue(json(auth, 201))
        server.enqueue(json(auth))
        val r = api.register("a@b.ro", "parola-lunga-123", "Ana")
        val l = api.login("a@b.ro", "parola-lunga-123")
        assertEquals("abc", r.accessToken)
        assertEquals("Ana", l.user.displayName)
        val first = server.takeRequest()
        assertEquals("POST", first.method)
        assertEquals("/api/v1/auth/register", first.path)
        assertTrue(first.body.readUtf8().contains("\"displayName\":\"Ana\""))
        assertEquals("/api/v1/auth/login", server.takeRequest().path)
    }

    @Test
    fun requestsCarryTheBearerTokenWhenThereIsOne() = runBlocking {
        server.enqueue(json("""{"items":[],"nextCursor":null}"""))
        api.groups()
        assertEquals("Bearer t0ken", server.takeRequest().getHeader("Authorization"))
        token = null
        server.enqueue(json("""{"items":[]}"""))
        api.groups()
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun groupsAndCreateGroup() = runBlocking {
        val group = """{"groupId":"g1","name":"Familia","createdBy":"u1","createdAt":"2026-11-16T09:00:00Z","myRole":"OWNER","memberCount":2}"""
        server.enqueue(json("""{"items":[$group],"nextCursor":null,"extra":"ignored"}"""))
        server.enqueue(json(group, 201))
        assertEquals("Familia", api.groups().single().name)
        assertEquals("/api/v1/groups?limit=100", server.takeRequest().path)
        assertEquals(2L, api.createGroup("Familia").memberCount)
        val create = server.takeRequest()
        assertEquals("POST", create.method)
        assertEquals("""{"name":"Familia"}""", create.body.readUtf8())
    }

    @Test
    fun startSharingSendsBothFlagsAndTheDuration() = runBlocking {
        server.enqueue(json(sharing))
        server.enqueue(json(sharing))
        api.startSharing("g1", 90)
        val withDuration = server.takeRequest()
        assertEquals("PUT", withDuration.method)
        assertEquals("/api/v1/groups/g1/me/sharing", withDuration.path)
        assertEquals("""{"sharingEnabled":true,"shareLiveLocation":true,"durationMinutes":90}""", withDuration.body.readUtf8())
        api.startSharing("g1", null)
        // no time limit: the field is left out, not sent as null
        assertEquals("""{"sharingEnabled":true,"shareLiveLocation":true}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun stopSharingAndMySharing() = runBlocking {
        server.enqueue(json("""{"groupId":"g1","userId":"u1","sharingEnabled":false,"shareLiveLocation":false}"""))
        server.enqueue(json("""{"items":[{"groupId":"g1","groupName":"Familia","expiresAt":"2026-11-16T10:00:00Z","remainingSeconds":1800,"updatedAt":"2026-11-16T09:00:00Z"}]}"""))
        assertFalse(api.stopSharing("g1").sharingEnabled)
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/api/v1/groups/g1/me/sharing", delete.path)
        assertEquals(1800L, api.mySharing().single().remainingSeconds)
        assertEquals("/api/v1/users/me/sharing", server.takeRequest().path)
    }

    @Test
    fun latestLocationsDecodeMembersWithAndWithoutAPoint() = runBlocking {
        server.enqueue(
            json(
                """{"items":[
                {"userId":"u2","displayName":"Ana","location":{"locationId":"l1","groupId":"g1","userId":"u2","latitude":44.43,"longitude":26.1,"accuracyM":12.5,"recordedAt":"2026-11-16T09:00:00Z","receivedAt":"2026-11-16T09:00:01Z"},"freshness":{"status":"RECENT"}},
                {"userId":"u3","displayName":"Mihai","location":null}],"nextCursor":null}""",
            ),
        )
        val items = api.latestLocations("g1")
        assertEquals(12.5, items[0].location?.accuracyM!!, 0.0)
        assertNull(items[1].location)
        assertEquals("/api/v1/groups/g1/locations/latest?limit=100", server.takeRequest().path)
    }

    @Test
    fun problemDetailsBecomeAnApiExceptionWithTheCode() = runBlocking {
        server.enqueue(json("""{"type":"x","title":"Not found","status":404,"code":"GROUP_NOT_FOUND"}""", 404))
        try {
            api.stopSharing("nope")
            fail("expected an exception")
        } catch (e: ApiException) {
            assertEquals(404, e.status)
            assertEquals("GROUP_NOT_FOUND", e.code)
            assertFalse(e.unauthorized)
            assertFalse(e.unreachable)
        }
    }

    @Test
    fun anEmptyOrUnreadableErrorBodyStillGivesTheStatus() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(json("<html>oops</html>", 500))
        try {
            api.groups()
            fail()
        } catch (e: ApiException) {
            assertTrue(e.unauthorized)
            assertNull(e.code)
        }
        try {
            api.groups()
            fail()
        } catch (e: ApiException) {
            assertEquals(500, e.status)
        }
    }

    @Test
    fun anUnreachableServerIsStatusZero() = runBlocking {
        server.shutdown()
        try {
            api.groups()
            fail()
        } catch (e: ApiException) {
            assertTrue(e.unreachable)
            assertEquals("NETWORK", e.code)
        }
    }

    @Test
    fun invitationsUseTheRoutesAndShapesOfTheBackend() = runBlocking {
        val sent = """{"invitationId":"i1","groupId":"g1","email":"a@b.ro","status":"PENDING","createdAt":"2026-11-16T09:00:00Z","expiresAt":"2026-11-23T09:00:00Z"}"""
        val received = """{"invitationId":"i2","groupId":"g9","groupName":"Sinaia","invitedBy":{"userId":"u2","displayName":"Ana"},"status":"PENDING","createdAt":"2026-11-16T09:00:00Z","expiresAt":"2026-11-23T09:00:00Z"}"""
        server.enqueue(json(sent, 201))
        server.enqueue(json("""{"items":[$sent],"nextCursor":null}"""))
        server.enqueue(json("""{"items":[$received],"nextCursor":null}"""))
        assertEquals("PENDING", api.invite("g1", "a@b.ro").status)
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/api/v1/groups/g1/invitations", post.path)
        assertTrue(post.body.readUtf8().contains("""email":"a@b.ro"""))
        assertEquals("a@b.ro", api.sentInvitations("g1").single().email)
        assertEquals("/api/v1/groups/g1/invitations?limit=100", server.takeRequest().path)
        assertEquals("Ana", api.receivedInvitations().single().invitedBy.displayName)
        assertEquals("/api/v1/invitations?limit=100", server.takeRequest().path)
    }

    @Test
    fun membersUseTheRoutesAndShapesOfTheBackend() = runBlocking {
        server.enqueue(json("""{"userId":"u1","email":"ana@b.ro","displayName":"Ana","createdAt":"2026-12-01T09:00:00Z"}"""))
        server.enqueue(json("""{"items":[{"userId":"u1","displayName":"Ana","role":"OWNER","joinedAt":"2026-12-01T09:00:00Z"}],"nextCursor":null}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(json("""{"type":"x","title":"Owner cannot leave","status":409,"code":"OWNER_CANNOT_LEAVE"}""", 409))

        assertEquals("u1", api.me().userId)
        assertEquals("/api/v1/users/me", server.takeRequest().path)

        val member = api.groupMembers("g1").single()
        assertEquals("OWNER", member.role)
        assertEquals("/api/v1/groups/g1/members?limit=100", server.takeRequest().path)

        api.removeMember("g1", "u3")
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/api/v1/groups/g1/members/u3", delete.path)

        try {
            api.removeMember("g1", "u1")
            fail("expected an exception")
        } catch (e: ApiException) {
            assertEquals(409, e.status)
            assertEquals("OWNER_CANNOT_LEAVE", e.code)
        }
    }

    @Test
    fun answeringAnInvitationUsesTheRoutesOfTheBackend() = runBlocking {
        server.enqueue(json("""{"groupId":"g9","userId":"u1","role":"MEMBER","joinedAt":"2026-12-14T09:00:00Z"}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(json("""{"type":"x","title":"Invitation expired","status":409,"code":"INVITATION_EXPIRED"}""", 409))

        api.acceptInvitation("i2")
        val accept = server.takeRequest()
        assertEquals("POST", accept.method)
        assertEquals("/api/v1/invitations/i2/accept", accept.path)
        assertEquals("Bearer t0ken", accept.getHeader("Authorization"))

        api.declineInvitation("i3")
        val decline = server.takeRequest()
        assertEquals("POST", decline.method)
        assertEquals("/api/v1/invitations/i3/decline", decline.path)

        try {
            api.acceptInvitation("i4")
            fail("expected an exception")
        } catch (e: ApiException) {
            assertEquals(409, e.status)
            assertEquals("INVITATION_EXPIRED", e.code)
        }
    }

    @Test
    fun deviceAndInvitationCodeRoutes() = runBlocking {
        val api = HttpCloseCircleApi(ApiClient(server.url("/").toString(), token = { "t" }))
        repeat(3) { server.enqueue(MockResponse().setResponseCode(204)) }
        api.registerDevice("fcm-1")
        api.unregisterDevice("fcm-1")
        api.redeemInvitation("K7M2Q-9XH4T")
        val sent = List(3) { server.takeRequest() }
        assertEquals(listOf("/api/v1/devices", "/api/v1/devices/unregister", "/api/v1/invitations/redeem"), sent.map { it.path })
        assertEquals("""{"fcmToken":"fcm-1"}""", sent[0].body.readUtf8())
        assertEquals("""{"code":"K7M2Q-9XH4T"}""", sent[2].body.readUtf8())
    }

    @Test
    fun zonesUseTheRoutesAndShapesOfTheBackend() = runBlocking {
        val zone = """{"zoneId":"z1","groupId":"g1","name":"Acasă","center":{"latitude":44.4268,"longitude":26.1025},"radiusM":150,"enabled":true,"createdBy":"u1","createdAt":"2026-12-09T10:00:00Z"}"""
        server.enqueue(json("""{"items":[$zone],"nextCursor":null}"""))
        server.enqueue(json(zone, 201))
        server.enqueue(json(zone.replace("150", "500")))
        server.enqueue(MockResponse().setResponseCode(204))

        val listed = api.zones("g1").single()
        assertEquals(44.4268, listed.center.latitude, 0.0)
        assertEquals("/api/v1/groups/g1/zones?limit=100", server.takeRequest().path)

        api.createZone("g1", com.closecircle.app.data.api.CreateZoneRequest("Acasă", com.closecircle.app.data.api.CenterDto(44.4268, 26.1025), 150))
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/api/v1/groups/g1/zones", post.path)
        // "enabled" is left out, so the server's default (active) applies
        assertEquals("""{"name":"Acasă","center":{"latitude":44.4268,"longitude":26.1025},"radiusM":150}""", post.body.readUtf8())

        assertEquals(500, api.updateZone("g1", "z1", com.closecircle.app.data.api.UpdateZoneRequest(radiusM = 500)).radiusM)
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/api/v1/groups/g1/zones/z1", patch.path)
        // only the changed field is sent
        assertEquals("""{"radiusM":500}""", patch.body.readUtf8())

        api.deleteZone("g1", "z1")
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/api/v1/groups/g1/zones/z1", delete.path)
    }

    @Test
    fun notificationsUseTheRoutesAndShapesOfTheBackend() = runBlocking {
        val n = """{"notificationId":"n1","groupId":"g1","type":"ZONE_ENTRY","createdAt":"2026-12-09T08:00:00Z","readAt":null,"data":{"memberId":"u2","displayName":"Ana","zoneId":"z1","zoneName":"Acasă","eventAt":"2026-12-09T07:59:00Z"}}"""
        server.enqueue(json("""{"items":[$n],"nextCursor":null}"""))
        server.enqueue(json(n.replace("\"readAt\":null", "\"readAt\":\"2026-12-09T08:05:00Z\"")))

        val item = api.notifications().single()
        assertEquals("Ana", item.data.displayName)
        assertEquals("2026-12-09T07:59:00Z", item.data.eventAt)
        assertNull(item.data.delayed) // notifications stored before T-16 have no flag
        assertNull(item.readAt)
        assertEquals("/api/v1/notifications?limit=100", server.takeRequest().path)

        assertEquals("2026-12-09T08:05:00Z", api.markNotificationRead("n1").readAt)
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/api/v1/notifications/n1", patch.path)
        assertEquals("""{"read":true}""", patch.body.readUtf8())
    }

    @Test
    fun anInvitationConflictKeepsItsCode() = runBlocking {
        server.enqueue(json("""{"code":"ALREADY_MEMBER","title":"Already a member","status":409}""", 409))
        try {
            api.invite("g1", "a@b.ro")
            fail("expected a conflict")
        } catch (e: ApiException) {
            assertEquals(409, e.status)
            assertEquals("ALREADY_MEMBER", e.code)
        }
    }
}

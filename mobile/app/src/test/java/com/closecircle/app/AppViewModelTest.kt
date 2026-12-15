package com.closecircle.app

import com.closecircle.app.data.AppRepository
import com.closecircle.app.data.DurId
import com.closecircle.app.data.Session
import com.closecircle.app.data.UserPrefs
import com.closecircle.app.data.api.ApiException
import com.closecircle.app.data.api.GroupDto
import com.closecircle.app.data.api.InvitationDto
import com.closecircle.app.data.api.InviterDto
import com.closecircle.app.data.api.LatestLocationDto
import com.closecircle.app.data.api.LocationDto
import com.closecircle.app.data.api.MemberDto
import com.closecircle.app.data.Person
import com.closecircle.app.data.canLeave
import com.closecircle.app.data.canRemove
import com.closecircle.app.data.api.ReceivedInvitationDto
import com.closecircle.app.data.api.SharedGroupDto
import com.closecircle.app.data.AlertItem
import com.closecircle.app.data.AlertNotifier
import com.closecircle.app.data.api.NotificationDataDto
import com.closecircle.app.data.api.NotificationDto
import com.closecircle.app.data.api.CenterDto
import com.closecircle.app.data.api.ZoneDto
import com.closecircle.app.domain.ZoneForm
import com.closecircle.app.ui.Auth
import com.closecircle.app.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val NOW = 1_800_000_000_000L

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {
    private val api = FakeApi()
    private val store = MemoryTokenStore()
    private val prefsStore = MemoryDataStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        api.groups = mutableListOf(GroupDto("g1", "Familia", 3, "OWNER"), GroupDto("g2", "Bunicii", 2, "MEMBER"))
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val shown = mutableListOf<List<AlertItem>>()

    private var pushToken: String? = "tok-123"

    private fun vm() = AppViewModel(
        api, AppRepository(api), Session(store), UserPrefs(prefsStore), clock = { NOW }, pollMs = null,
        notifier = AlertNotifier { shown += it }, pushToken = { pushToken },
    )

    @Test
    fun signingInRegistersThePhoneForPushAndSigningOutRemovesIt() {
        val v = signedIn()
        assertTrue("registerDevice tok-123" in api.calls)

        v.signOut()
        // Removed before the session token is dropped, so the request is still authorized.
        assertTrue(api.calls.indexOf("unregisterDevice tok-123") > api.calls.indexOf("registerDevice tok-123"))
        assertEquals(Auth.SignedOut(), v.ui.value.auth)
    }

    @Test
    fun withoutAPushTokenOrWhenRegistrationFailsTheAppStillWorks() {
        pushToken = null
        signedIn()
        assertTrue(api.calls.none { it.startsWith("registerDevice") })

        pushToken = "tok-123"
        api.failNext = ApiException(0, null)
        val v = vm()
        v.signOut() // unregister fails: sign-out still completes
        assertEquals(Auth.SignedOut(), v.ui.value.auth)
    }

    @Test
    fun anInvitationCodeJoinsTheGroupAndExplainsWhyItFailed() {
        val v = signedIn()
        v.openInvite("k7m2q-9xh4t")
        assertTrue(v.ui.value.openAlerts)
        assertEquals("k7m2q-9xh4t", v.ui.value.inviteCode)

        v.redeemInvite()
        assertTrue("redeem k7m2q-9xh4t" in api.calls)
        assertEquals("", v.ui.value.inviteCode)
        assertEquals("Te-ai alăturat grupului", v.ui.value.toast)

        v.setInviteCode("ZZZZZ-ZZZZZ")
        api.failNext = ApiException(404, "INVITATION_NOT_FOUND")
        v.redeemInvite()
        assertEquals("Cod greșit sau trimis către alt email.", v.ui.value.toast)
        api.failNext = ApiException(409, "ALREADY_MEMBER")
        v.redeemInvite()
        assertEquals("Ești deja membru al grupului.", v.ui.value.toast)
        api.failNext = ApiException(409, "INVITATION_EXPIRED")
        v.redeemInvite()
        assertEquals("Invitația a expirat. Cere una nouă.", v.ui.value.toast)

        v.setInviteCode(" ")
        v.redeemInvite()
        assertEquals("Introdu codul din email.", v.ui.value.toast)
    }

    private fun signedIn(): AppViewModel {
        store.token = "saved"
        return vm()
    }

    @Test
    fun withoutASavedTokenTheUserIsSignedOut() {
        assertEquals(Auth.SignedOut(), vm().ui.value.auth)
    }

    @Test
    fun aSavedTokenSignsInAndLoadsTheGroups() {
        val v = signedIn()
        assertEquals(Auth.SignedIn, v.ui.value.auth)
        assertEquals(listOf("Familia", "Bunicii"), v.ui.value.groups.map { it.name })
        assertEquals("g1", v.ui.value.groupId)
        assertTrue(v.ui.value.loaded)
    }

    @Test
    fun signInStoresTheTokenAndLoads() {
        val v = vm()
        v.signIn(" ana@b.ro ", "parola")
        assertEquals(Auth.SignedIn, v.ui.value.auth)
        assertEquals("token-ana@b.ro", store.token) // the email is trimmed before it is sent
        assertTrue(v.ui.value.loaded)
    }

    @Test
    fun signInErrorsAreShownInRomanian() {
        val v = vm()
        api.failNext = ApiException(401, "INVALID_CREDENTIALS")
        v.signIn("a@b.ro", "gresita")
        assertEquals(Auth.SignedOut(error = "Email sau parolă greșite."), v.ui.value.auth)
        api.failNext = ApiException(0, "NETWORK")
        v.signIn("a@b.ro", "x")
        assertEquals("Nu mă pot conecta la server.", (v.ui.value.auth as Auth.SignedOut).error)
        v.signIn("", "x")
        assertEquals("Introdu emailul și parola.", (v.ui.value.auth as Auth.SignedOut).error)
    }

    @Test
    fun registerChecksTheBackendRulesFirst() {
        val v = vm()
        v.register("a@b.ro", "scurta", "Ana")
        assertEquals("Parola trebuie să aibă cel puțin 12 caractere.", (v.ui.value.auth as Auth.SignedOut).error)
        v.register("a@b.ro", "o-parola-destul-de-lunga", "  ")
        assertEquals("Scrie numele tău.", (v.ui.value.auth as Auth.SignedOut).error)
        assertTrue(api.calls.none { it.startsWith("register") })
        v.register("a@b.ro", "o-parola-destul-de-lunga", "Ana")
        assertEquals(Auth.SignedIn, v.ui.value.auth)
        assertEquals("register a@b.ro", api.calls.first { it.startsWith("register") })
    }

    @Test
    fun anExistingEmailGetsItsOwnMessage() {
        val v = vm()
        api.failNext = ApiException(409, "EMAIL_TAKEN")
        v.register("a@b.ro", "o-parola-destul-de-lunga", "Ana")
        assertEquals("Există deja un cont cu acest email.", (v.ui.value.auth as Auth.SignedOut).error)
    }

    @Test
    fun anExpiredSessionSendsTheUserBackToSignIn() {
        val v = signedIn()
        api.failNext = ApiException(401, null)
        v.refresh()
        assertEquals(Auth.SignedOut(error = "Sesiunea a expirat. Autentifică-te din nou."), v.ui.value.auth)
        assertNull(store.token)
        assertTrue(v.ui.value.groups.isEmpty())
    }

    @Test
    fun signOutClearsTheToken() {
        val v = signedIn()
        v.signOut()
        assertEquals(Auth.SignedOut(), v.ui.value.auth)
        assertNull(store.token)
    }

    @Test
    fun otherErrorsBecomeAMessage() {
        val v = signedIn()
        api.failNext = ApiException(0, "NETWORK")
        v.refresh()
        assertEquals("Nu mă pot conecta la server.", v.ui.value.toast)
        assertEquals(Auth.SignedIn, v.ui.value.auth)
        v.consumeToast()
        assertNull(v.ui.value.toast)
        assertEquals("Datele trimise nu sunt valide.", AppViewModel.message(ApiException(400, null)))
        assertEquals("Nu ai voie să faci asta.", AppViewModel.message(ApiException(403, null)))
        assertEquals("Grupul nu mai există sau nu mai ești membru.", AppViewModel.message(ApiException(404, null)))
        assertEquals("Prea multe cereri. Încearcă mai târziu.", AppViewModel.message(ApiException(429, null)))
        assertEquals("Eroare de server (BOOM).", AppViewModel.message(ApiException(500, "BOOM")))
        assertEquals("Emailul sau parola nu sunt valide.", AppViewModel.authMessage(ApiException(400, null)))
    }

    @Test
    fun selectingAGroupLoadsItsMembers() {
        api.latest["g2"] = listOf(LatestLocationDto("u9", "Ioana", LocationDto(44.0, 26.0, 10.0, java.time.Instant.ofEpochMilli(NOW).toString())))
        val v = signedIn()
        assertTrue(v.ui.value.members.isEmpty())
        v.selectGroup("g2")
        assertEquals("g2", v.ui.value.groupId)
        assertEquals(listOf("Ioana"), v.ui.value.members.map { it.name })
    }

    @Test
    fun aGroupThatDisappearedFallsBackToTheFirst() {
        val v = signedIn()
        v.selectGroup("g2")
        api.groups.removeAll { it.groupId == "g2" }
        v.refresh()
        assertEquals("g1", v.ui.value.groupId)
    }

    @Test
    fun togglingSharingCallsTheRightEndpointAndRefreshes() {
        val v = signedIn()
        val g1 = v.ui.value.groups.first()
        v.toggleGroup(g1)
        assertTrue(api.calls.contains("start g1 60")) // starts with the shortest quick option
        assertTrue(v.ui.value.groups.first().on)
        assertEquals("Partajare activată în Familia", v.ui.value.toast)
        v.toggleGroup(v.ui.value.groups.first())
        assertTrue(api.calls.contains("stop g1"))
        assertFalse(v.ui.value.groups.first().on)
    }

    @Test
    fun pickingADurationSendsItAndShowsIt() {
        val v = signedIn()
        v.pickDuration(v.ui.value.groups.first(), DurId.H8, "8 ore")
        assertTrue(api.calls.contains("start g1 480"))
        assertEquals("Durată trimisă: 8 ore", v.ui.value.toast)
    }

    @Test
    fun customDurationIsRangeChecked() {
        val v = signedIn()
        val g = v.ui.value.groups.first()
        assertFalse(v.applyCustom(g, 4))
        assertFalse(v.applyCustom(g, 7 * 24 * 60 + 1))
        assertTrue(api.calls.none { it.startsWith("start") })
        assertTrue(v.applyCustom(g, 90))
        assertTrue(api.calls.contains("start g1 90"))
        assertEquals("Durată trimisă: 1 h 30 min", v.ui.value.toast)
    }

    @Test
    fun stopAllRevokesOnlyTheGroupsThatAreOn() {
        api.shared = mutableListOf(SharedGroupDto("g1", "Familia", null, null, null))
        val v = signedIn()
        v.stopAll()
        assertEquals(listOf("stop g1"), api.calls.filter { it.startsWith("stop") })
        assertTrue(v.ui.value.groups.none { it.on })
        assertEquals("Partajarea a fost oprită în toate grupurile", v.ui.value.toast)
    }

    @Test
    fun createGroupValidatesTheName() {
        val v = signedIn()
        assertEquals("Scrie un nume pentru grup.", v.createGroup("   "))
        assertEquals("Maximum 100 de caractere.", v.createGroup("x".repeat(101)))
        assertNull(v.createGroup("  Prieteni  "))
        assertTrue(api.calls.contains("createGroup Prieteni"))
        assertTrue(v.ui.value.groups.any { it.name == "Prieteni" })
    }

    private fun received(id: String = "i1") =
        ReceivedInvitationDto(id, "g9", "Vacanța", InviterDto("u2", "Ana"), "PENDING", "2026-11-16T09:00:00Z", "2026-11-23T09:00:00Z")

    private fun sentInvite(id: String, email: String, status: String = "PENDING") =
        InvitationDto(id, "g1", email, status, "2026-11-16T09:00:00Z", "2026-11-23T09:00:00Z")

    @Test
    fun receivedInvitationsComeFromTheServer() {
        api.received = mutableListOf(received())
        val v = signedIn()
        val inv = v.ui.value.invites.single()
        assertEquals("Ana", inv.by)
        assertEquals("Vacanța", inv.group)
        assertEquals(java.time.Instant.parse("2026-11-23T09:00:00Z").toEpochMilli(), inv.expiresAt)
    }

    @Test
    fun acceptingAnInvitationJoinsTheGroupAndRemovesTheCard() {
        api.received = mutableListOf(received())
        val v = signedIn()
        v.answerInvite(v.ui.value.invites.single(), accept = true)
        assertTrue("accept i1" in api.calls)
        assertTrue(v.ui.value.invites.isEmpty())
        assertTrue(v.ui.value.groups.any { it.id == "g9" && it.name == "Vacanța" })
        assertEquals("Te-ai alăturat grupului „Vacanța”", v.ui.value.toast)
    }

    @Test
    fun decliningAnInvitationRemovesTheCardWithoutJoining() {
        api.received = mutableListOf(received())
        val v = signedIn()
        v.answerInvite(v.ui.value.invites.single(), accept = false)
        assertTrue("decline i1" in api.calls)
        assertTrue(v.ui.value.invites.isEmpty())
        assertFalse(v.ui.value.groups.any { it.id == "g9" })
        assertEquals("Ai refuzat invitația în „Vacanța”", v.ui.value.toast)
    }

    @Test
    fun anInvitationThatCanNoLongerBeAnsweredSaysWhyAndDisappears() {
        api.received = mutableListOf(received())
        val v = signedIn()
        val inv = v.ui.value.invites.single()
        // It expired on the server while the card was on screen.
        api.received.clear()
        api.failNext = ApiException(409, "INVITATION_EXPIRED")
        v.answerInvite(inv, accept = true)
        assertEquals("Invitația a expirat. Cere una nouă.", v.ui.value.toast)
        assertTrue(v.ui.value.invites.isEmpty())
        assertFalse(v.ui.value.groups.any { it.id == "g9" })
    }

    @Test
    fun anOwnerSeesTheSentInvitationsAndAMemberDoesNot() {
        api.sent["g1"] = listOf(sentInvite("s1", "tudor@b.ro"), sentInvite("s2", "elena@b.ro", "EXPIRED"))
        val v = signedIn() // g1: OWNER
        assertEquals(listOf("tudor@b.ro", "elena@b.ro"), v.ui.value.sent.map { it.email })
        v.selectGroup("g2") // MEMBER
        assertTrue(v.ui.value.sent.isEmpty())
        assertTrue(api.calls.none { it == "sent g2" })
    }

    // members: leave a group or remove someone (SCRUM-14)

    private fun person(id: String, name: String, role: String) = MemberDto(id, name, role, "2026-12-01T09:00:00Z")

    /** g1: the signed-in user (u1) owns it with Dan (admin) and Ioana (member). g2: u1 is a plain member. */
    private fun withPeople() {
        api.people["g1"] = mutableListOf(person("u1", "Ana", "OWNER"), person("u2", "Dan", "ADMIN"), person("u3", "Ioana", "MEMBER"))
        api.people["g2"] = mutableListOf(person("u4", "Bunica", "OWNER"), person("u1", "Ana", "MEMBER"))
    }

    @Test
    fun theMemberListShowsEveryoneAndKnowsWhoIsMe() {
        withPeople()
        val v = signedIn()
        v.openMembers(v.ui.value.group!!)
        assertEquals(listOf("Ana", "Dan", "Ioana"), v.ui.value.people!!.map { it.name })
        assertEquals(listOf("OWNER", "ADMIN", "MEMBER"), v.ui.value.people!!.map { it.role })
        assertEquals("u1", v.ui.value.myId)
        v.closeMembers()
        assertNull(v.ui.value.people)
    }

    @Test
    fun theOwnerRemovesAMemberAndTheListUpdates() {
        withPeople()
        val v = signedIn()
        val g = v.ui.value.group!!
        v.openMembers(g)
        v.removeMember(g, v.ui.value.people!!.single { it.name == "Ioana" })
        assertTrue("removeMember g1 u3" in api.calls)
        assertEquals(listOf("Ana", "Dan"), v.ui.value.people!!.map { it.name })
        assertEquals(2, v.ui.value.groups.single { it.id == "g1" }.members)
        assertEquals("Ioana a fost eliminat din Familia", v.ui.value.toast)
    }

    @Test
    fun leavingAGroupClosesTheListAndMovesToAnotherGroup() {
        withPeople()
        val v = signedIn()
        v.selectGroup("g2")
        v.openMembers(v.ui.value.group!!)
        v.leaveGroup(v.ui.value.group!!)
        assertTrue("removeMember g2 u1" in api.calls)
        assertNull(v.ui.value.people)
        assertEquals(listOf("g1"), v.ui.value.groups.map { it.id })
        assertEquals("g1", v.ui.value.groupId)
        assertEquals("Ai părăsit grupul Bunicii", v.ui.value.toast)
    }

    @Test
    fun theOwnerWhoIsAloneLeavesAndTheGroupIsDeleted() {
        api.people["g1"] = mutableListOf(person("u1", "Ana", "OWNER"))
        val v = signedIn()
        v.openMembers(v.ui.value.group!!)
        v.leaveGroup(v.ui.value.group!!)
        assertTrue(v.ui.value.groups.none { it.id == "g1" })
        assertEquals("Grupul Familia a fost șters", v.ui.value.toast)
    }

    @Test
    fun theOwnerWithOtherMembersIsToldToRemoveThemFirst() {
        withPeople()
        val v = signedIn()
        v.openMembers(v.ui.value.group!!)
        v.leaveGroup(v.ui.value.group!!)
        assertEquals("Elimină mai întâi ceilalți membri, apoi poți părăsi grupul.", v.ui.value.toast)
        assertTrue(v.ui.value.groups.any { it.id == "g1" })
    }

    @Test
    fun whoMayRemoveWhomAndWhoMayLeaveFollowTheBackendRules() {
        val v = signedIn()
        val owned = v.ui.value.groups.single { it.id == "g1" } // OWNER
        val joined = v.ui.value.groups.single { it.id == "g2" } // MEMBER
        val admin = owned.copy(role = "ADMIN")
        val owner = Person("u9", "Bunica", "OWNER")
        val other = Person("u2", "Dan", "ADMIN")
        val me = Person("u1", "Ana", "MEMBER")

        assertTrue(owned.canRemove(other, "u1"))
        assertTrue(admin.canRemove(other, "u1"))
        assertFalse(admin.canRemove(owner, "u1"))
        assertFalse(joined.canRemove(other, "u1"))
        assertFalse(owned.canRemove(me, "u1")) // removing yourself is leaving

        assertTrue(joined.canLeave(5))
        assertTrue(admin.canLeave(5))
        assertFalse(owned.canLeave(3))
        assertTrue(owned.canLeave(1))
    }

    @Test
    fun inviteChecksTheEmailThenSendsAndRefreshes() {
        val v = signedIn()
        val g = v.ui.value.group!!
        assertEquals("Scrie o adresă de email validă.", v.invite(g, "nu-e-email"))
        assertEquals("Scrie o adresă de email validă.", v.invite(g, "  "))
        assertTrue(api.calls.none { it.startsWith("invite") })
        assertNull(v.invite(g, "  tudor@b.ro "))
        assertTrue(api.calls.contains("invite g1 tudor@b.ro")) // trimmed before it is sent
        assertEquals("Invitație trimisă către tudor@b.ro", v.ui.value.toast)
        assertEquals(listOf("tudor@b.ro"), v.ui.value.sent.map { it.email })
    }

    @Test
    fun inviteConflictsGetTheirOwnMessages() {
        val v = signedIn()
        val g = v.ui.value.group!!
        api.failNext = ApiException(409, "ALREADY_MEMBER")
        v.invite(g, "a@b.ro")
        assertEquals("Persoana e deja membră a grupului.", v.ui.value.toast)
        api.failNext = ApiException(409, "INVITATION_ALREADY_PENDING")
        v.invite(g, "a@b.ro")
        assertEquals("Are deja o invitație în așteptare.", v.ui.value.toast)
    }

    @Test
    fun aServerWithoutInvitationRoutesDoesNotBreakTheGroups() {
        api.failReceived = ApiException(404, "NOT_FOUND")
        val v = signedIn()
        assertEquals(Auth.SignedIn, v.ui.value.auth)
        assertEquals(2, v.ui.value.groups.size)
        assertTrue(v.ui.value.invites.isEmpty())
        assertNull(v.ui.value.toast)
        api.failReceived = ApiException(401, null)
        v.refresh()
        assertTrue(v.ui.value.auth is Auth.SignedOut) // an expired token is still caught here
    }

    @Test
    fun zoneAlertChoicesToggle() {
        val v = signedIn()
        val key = "z1-u2-in"
        assertTrue(v.ui.value.zoneNotify.isEmpty()) // nothing is chosen for the user
        v.toggleZoneNotify(key)
        assertTrue(key in v.ui.value.zoneNotify)
        v.toggleZoneNotify(key)
        assertFalse(key in v.ui.value.zoneNotify)
        v.showMessage("salut")
        assertEquals("salut", v.ui.value.toast)
    }

    private fun zone(id: String, name: String, enabled: Boolean = true) = ZoneDto(id, "g1", name, CenterDto(44.43, 26.1), 150, enabled)

    @Test
    fun zonesOfTheSelectedGroupComeFromTheServer() {
        api.zones["g1"] = mutableListOf(zone("z1", "Acasă"))
        api.zones["g2"] = mutableListOf(zone("z2", "Școala"), zone("z3", "Bunicii"))
        val v = signedIn()
        assertEquals(listOf("Acasă"), v.ui.value.zones.map { it.name })
        assertEquals(150, v.ui.value.zones.single().radiusM)
        v.selectGroup("g2")
        assertEquals(listOf("Școala", "Bunicii"), v.ui.value.zones.map { it.name })
        assertTrue("zones g2" in api.calls)
    }

    @Test
    fun aServerWithoutZoneRoutesDoesNotBreakTheRest() {
        api.failZones = ApiException(404, null)
        val v = signedIn()
        assertEquals(2, v.ui.value.groups.size)
        assertTrue(v.ui.value.zones.isEmpty())
        assertNull(v.ui.value.toast)
        api.failZones = ApiException(401, null)
        v.refresh()
        assertTrue(v.ui.value.auth is Auth.SignedOut)
    }

    @Test
    fun anOwnerCreatesAZoneWithNameCenterAndRadius() {
        val v = signedIn()
        val g = v.ui.value.group!!
        assertTrue(g.canManageZones)
        assertNull(v.createZone(g, ZoneForm(" Acasă ", 44.4268, 26.1025, 150)))
        assertTrue("createZone g1 Acasă 44.4268,26.1025 150" in api.calls)
        assertEquals(listOf("Acasă"), v.ui.value.zones.map { it.name })
        assertEquals("Zonă creată: Acasă", v.ui.value.toast)
    }

    @Test
    fun anInvalidZoneIsNotSent() {
        val v = signedIn()
        val g = v.ui.value.group!!
        assertEquals("Scrie un nume pentru zonă.", v.createZone(g, ZoneForm("  ", 44.0, 26.0, 150)))
        assertEquals(
            "Alege centrul zonei: atinge harta sau trage punctul.",
            v.updateZone(g, com.closecircle.app.data.Zone("z", "A", 0.0, 0.0, 100, true), ZoneForm("A", null, null, 150)),
        )
        assertTrue(api.calls.none { it.startsWith("createZone") || it.startsWith("updateZone") })
    }

    @Test
    fun anOwnerEditsDisablesAndDeletesAZone() {
        api.zones["g1"] = mutableListOf(zone("z1", "Acasă"))
        val v = signedIn()
        val g = v.ui.value.group!!
        val z = v.ui.value.zones.single()

        assertNull(v.updateZone(g, z, ZoneForm("Casa nouă", 45.0, 25.0, 300)))
        val edited = v.ui.value.zones.single()
        assertEquals("Casa nouă", edited.name)
        assertEquals(45.0, edited.latitude, 0.0)
        assertEquals(300, edited.radiusM)
        assertEquals("Zonă actualizată: Casa nouă", v.ui.value.toast)

        v.setZoneEnabled(g, edited, false)
        assertFalse(v.ui.value.zones.single().enabled)
        assertEquals("Zona Casa nouă este dezactivată", v.ui.value.toast)

        v.toggleZoneNotify("z1-u2-in")
        v.deleteZone(g, v.ui.value.zones.single())
        assertTrue(v.ui.value.zones.isEmpty())
        assertTrue(v.ui.value.zoneNotify.isEmpty()) // the choices for a deleted zone go with it
        assertEquals("Zona Casa nouă a fost ștearsă", v.ui.value.toast)
    }

    @Test
    fun aZoneDeletedMeanwhileGetsItsOwnMessage() {
        val v = signedIn()
        val g = v.ui.value.group!!
        v.deleteZone(g, com.closecircle.app.data.Zone("gone", "Veche", 0.0, 0.0, 100, true))
        assertEquals("Zona nu mai există.", v.ui.value.toast)
    }

    @Test
    fun plainMembersCannotManageZones() {
        val v = signedIn()
        v.selectGroup("g2")
        assertFalse(v.ui.value.group!!.canManageZones)
    }

    private fun entry(id: String, name: String = "Ana", read: Boolean = false) =
        NotificationDto(id, "g1", "ZONE_ENTRY", "2026-12-09T08:00:00Z", if (read) "2026-12-09T08:05:00Z" else null,
            NotificationDataDto("u2", name, "z1", "Acasă", "2026-12-09T07:59:00Z"))

    @Test
    fun alertsComeFromTheServerWithTheGroupName() {
        api.notifications = mutableListOf(entry("n1"))
        val v = signedIn()
        val a = v.ui.value.alerts.single()
        assertEquals("Ana a ajuns la Acasă", a.sentence)
        assertTrue(a.meta.endsWith("Familia"))
        assertTrue(v.ui.value.alertsBadge)
    }

    @Test
    fun onlyAlertsThatArriveLaterBecomeSystemNotifications() {
        api.notifications = mutableListOf(entry("old"))
        val v = signedIn()
        assertTrue(shown.isEmpty()) // what happened while the app was closed is only listed

        api.notifications.add(0, entry("n2", "Mihai"))
        api.notifications.add(0, entry("seen", read = true))
        v.refresh()
        assertEquals(listOf(listOf("Mihai a ajuns la Acasă")), shown.map { list -> list.map { it.sentence } })

        v.refresh() // nothing new: nothing shown again
        assertEquals(1, shown.size)
    }

    @Test
    fun openingTheAlertsMarksThemRead() {
        api.notifications = mutableListOf(entry("n1"), entry("n2", read = true))
        val v = signedIn()
        v.markAlertsRead()
        assertTrue(v.ui.value.alerts.none { it.unread })
        assertFalse(v.ui.value.alertsBadge)
        assertEquals(listOf("read n1"), api.calls.filter { it.startsWith("read") }) // only the unread one
        v.markAlertsRead()
        assertEquals(1, api.calls.count { it.startsWith("read") }) // nothing left to send
    }

    @Test
    fun aServerWithoutNotificationRoutesDoesNotBreakTheRest() {
        api.failNotifications = ApiException(404, null)
        val v = signedIn()
        assertEquals(2, v.ui.value.groups.size)
        assertTrue(v.ui.value.alerts.isEmpty())
        assertNull(v.ui.value.toast)
        api.failNotifications = ApiException(401, null)
        v.refresh()
        assertTrue(v.ui.value.auth is Auth.SignedOut)
    }

    @Test
    fun anExpiredSessionWhileMarkingReadSignsOut() {
        api.notifications = mutableListOf(entry("n1"))
        val v = signedIn()
        api.failNext = ApiException(401, null)
        v.markAlertsRead()
        assertTrue(v.ui.value.auth is Auth.SignedOut)
    }

    @Test
    fun signingOutForgetsWhichAlertsWereSeen() {
        api.notifications = mutableListOf(entry("n1"))
        val v = signedIn()
        v.signOut()
        assertTrue(v.ui.value.alerts.isEmpty())
        v.signIn("ana@b.ro", "parola")
        assertTrue(shown.isEmpty()) // after signing in again, the first load is quiet again
    }

    @Test
    fun aTappedNotificationOpensTheAlertsOnce() {
        val v = signedIn()
        v.openAlerts()
        assertTrue(v.ui.value.openAlerts)
        v.alertsOpened()
        assertFalse(v.ui.value.openAlerts)
    }

    @Test
    fun elderModeIsOffByDefault() {
        assertFalse(signedIn().ui.value.elder)
    }

    @Test
    fun turningElderModeOnAppliesAtOnceAndIsKeptAfterTheAppIsReopened() {
        val v = signedIn()
        v.setElder(true)
        assertTrue(v.ui.value.elder)
        assertEquals("Mod pentru persoane în vârstă activat", v.ui.value.toast)
        // closing and reopening the app is a new view model reading the same store
        assertTrue(signedIn().ui.value.elder)
    }

    @Test
    fun turningElderModeOffRestoresTheStandardInterface() {
        val v = signedIn()
        v.setElder(true)
        v.setElder(false)
        assertFalse(v.ui.value.elder)
        assertEquals("Interfața standard a fost restabilită", v.ui.value.toast)
        assertFalse(signedIn().ui.value.elder)
    }

    @Test
    fun signingOutKeepsTheElderChoice() {
        val v = signedIn()
        v.setElder(true)
        v.signOut()
        assertTrue(v.ui.value.elder)
        assertEquals(Auth.SignedOut(), v.ui.value.auth)
    }
}

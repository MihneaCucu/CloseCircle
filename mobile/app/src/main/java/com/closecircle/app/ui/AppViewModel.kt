package com.closecircle.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.closecircle.app.CloseCircleApp
import com.closecircle.app.data.AlertItem
import com.closecircle.app.data.AlertNotifier
import com.closecircle.app.data.AppRepository
import com.closecircle.app.data.DurId
import com.closecircle.app.data.Group
import com.closecircle.app.data.Invite
import com.closecircle.app.data.Member
import com.closecircle.app.data.Person
import com.closecircle.app.data.SentInvite
import com.closecircle.app.data.Session
import com.closecircle.app.data.UserPrefs
import com.closecircle.app.data.Zone
import com.closecircle.app.data.api.ApiException
import com.closecircle.app.data.api.CloseCircleApi
import com.closecircle.app.domain.ZoneForm
import com.closecircle.app.domain.lengthText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val POLL_MS = 30_000L
private const val INVITE_CODE_MAX = 32
private const val MAX_CUSTOM_MIN = 7 * 24 * 60 // the backend accepts 1 minute to 7 days
const val MIN_CUSTOM_MIN = 5
const val MIN_PASSWORD_CHARS = 12 // backend rule, checked here to save a round trip
private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$") // light check; the backend validates the address for real

sealed interface Auth {
    data object Checking : Auth
    data class SignedOut(val error: String? = null, val busy: Boolean = false) : Auth
    data object SignedIn : Auth
}

data class UiState(
    val auth: Auth = Auth.Checking,
    val groups: List<Group> = emptyList(),
    val members: List<Member> = emptyList(),
    val groupId: String? = null,
    /** True once the first answer from the server arrived, so an empty list means "no groups", not "still loading". */
    val loaded: Boolean = false,
    /** Elderly mode: large text, high contrast, big buttons and only the essential actions. */
    val elder: Boolean = false,
    val now: Long = 0,
    val toast: String? = null,
    val invites: List<Invite> = emptyList(),
    /** Invitations sent from the selected group; only loaded for its owner or admins. */
    val sent: List<SentInvite> = emptyList(),
    /** Zone arrivals and departures for the signed-in user, newest first, from the backend. */
    val alerts: List<AlertItem> = emptyList(),
    /** Set when the user tapped a system notification: the app should open the Alerte tab. */
    val openAlerts: Boolean = false,
    /** A code from an invitation email (typed, or opened from its link), waiting in the "Am un cod" field. */
    val inviteCode: String = "",
    /** Zones of the selected group, from the backend. */
    val zones: List<Zone> = emptyList(),
    /** Which arrivals/departures the user wants to hear about ("zoneId-memberId-in|out"). Kept on the phone for now. */
    val zoneNotify: Set<String> = emptySet(),
    /** Everyone in the selected group, while its member list is open; null when the list is closed. */
    val people: List<Person>? = null,
    /** The signed-in user's id, loaded with the first member list (it marks "you" there). */
    val myId: String? = null,
) {
    val group: Group? get() = groups.firstOrNull { it.id == groupId }

    /** Something on the Alerte tab needs attention: an invitation or an alert not seen yet. */
    val alertsBadge: Boolean get() = invites.isNotEmpty() || alerts.any { it.unread }
}

class AppViewModel(
    private val api: CloseCircleApi,
    private val repo: AppRepository,
    private val session: Session,
    private val prefs: UserPrefs,
    private val clock: () -> Long = System::currentTimeMillis,
    pollMs: Long? = POLL_MS,
    private val notifier: AlertNotifier = AlertNotifier { },
    /** This phone's FCM token, or null when push is not set up (no Firebase config, or no Google services). */
    private val pushToken: suspend () -> String? = { null },
) : ViewModel() {
    private val _ui = MutableStateFlow(UiState(now = clock()))

    /** Alerts already known to this session; only the ones that appear later become system notifications. */
    private val seenAlerts = mutableSetOf<String>()
    private var alertsLoaded = false
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch { prefs.elder.collect { on -> _ui.update { it.copy(elder = on) } } }
        viewModelScope.launch {
            session.load()
            if (session.token != null) {
                _ui.update { it.copy(auth = Auth.SignedIn) }
                registerPush()
                refreshNow()
            } else {
                _ui.update { it.copy(auth = Auth.SignedOut()) }
            }
        }
        if (pollMs != null) {
            viewModelScope.launch {
                while (true) {
                    delay(pollMs)
                    if (_ui.value.auth == Auth.SignedIn) refreshNow()
                }
            }
        }
    }

    // sign in / out

    fun signIn(email: String, password: String) = authenticate(email, password) { api.login(email.trim(), password) }

    fun register(email: String, password: String, displayName: String) {
        when {
            displayName.isBlank() -> return failAuth("Scrie numele tău.")
            password.length < MIN_PASSWORD_CHARS -> return failAuth("Parola trebuie să aibă cel puțin $MIN_PASSWORD_CHARS caractere.")
        }
        authenticate(email, password) { api.register(email.trim(), password, displayName.trim()) }
    }

    private fun failAuth(message: String) = _ui.update { it.copy(auth = Auth.SignedOut(error = message)) }

    private fun authenticate(email: String, password: String, call: suspend () -> com.closecircle.app.data.api.AuthResponse) {
        if (email.isBlank() || password.isEmpty()) return failAuth("Introdu emailul și parola.")
        _ui.update { it.copy(auth = Auth.SignedOut(busy = true)) }
        viewModelScope.launch {
            try {
                session.signIn(call().accessToken)
                _ui.update { it.copy(auth = Auth.SignedIn) }
                registerPush()
                refreshNow()
            } catch (e: ApiException) {
                failAuth(authMessage(e))
            }
        }
    }

    fun signOut(message: String? = null) {
        viewModelScope.launch {
            // While the token is still valid, so the server stops pushing this account's alerts to this phone.
            unregisterPush()
            session.signOut()
            _ui.update { UiState(auth = Auth.SignedOut(error = message), elder = it.elder, now = clock()) }
            seenAlerts.clear()
            alertsLoaded = false
        }
    }

    /** Best effort: push is only a faster path, the poll below still brings every alert. */
    private suspend fun registerPush() {
        try {
            pushToken()?.let { api.registerDevice(it) }
        } catch (_: Exception) {
        }
    }

    private suspend fun unregisterPush() {
        try {
            pushToken()?.let { api.unregisterDevice(it) }
        } catch (_: Exception) {
        }
    }

    // reading

    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    private suspend fun refreshNow() {
        val now = clock()
        try {
            val groups = repo.groups(now)
            val id = _ui.value.groupId?.takeIf { sel -> groups.any { it.id == sel } } ?: groups.firstOrNull()?.id
            val members = if (id != null) repo.members(id, now) else emptyList()
            _ui.update { it.copy(groups = groups, groupId = id, members = members, now = now, loaded = true) }
        } catch (e: ApiException) {
            handle(e)
            return
        }
        refreshInvites()
        refreshZones()
        refreshAlerts()
    }

    /**
     * Separate too, so a server without notification routes still shows everything else.
     * The first answer after sign-in only fills the list: what happened while the app was closed is shown there,
     * not as a burst of system notifications. Later answers announce each new unread alert once.
     */
    private suspend fun refreshAlerts() {
        try {
            val alerts = repo.alerts(_ui.value.groups.associate { it.id to it.name })
            val fresh = alerts.filter { it.unread && it.id !in seenAlerts }
            if (alertsLoaded && fresh.isNotEmpty()) notifier.show(fresh)
            seenAlerts += alerts.map { it.id }
            alertsLoaded = true
            _ui.update { it.copy(alerts = alerts) }
        } catch (e: ApiException) {
            if (e.unauthorized) handle(e)
        }
    }

    /** Called while the Alerte screen is shown: everything listed there now counts as seen. */
    fun markAlertsRead() {
        val unread = _ui.value.alerts.filter { it.unread }.map { it.id }
        if (unread.isEmpty()) return
        // Shown as read at once; if a request fails, the next refresh brings the true state back.
        _ui.update { s -> s.copy(alerts = s.alerts.map { if (it.id in unread) it.copy(unread = false) else it }) }
        viewModelScope.launch {
            try {
                unread.forEach { repo.markAlertRead(it) }
            } catch (e: ApiException) {
                if (e.unauthorized) handle(e)
            }
        }
    }

    /** A system notification was tapped. */
    fun openAlerts() = _ui.update { it.copy(openAlerts = true) }

    fun alertsOpened() = _ui.update { it.copy(openAlerts = false) }

    /** The link in an invitation email was opened: show the Alerte tab with the code filled in. */
    fun openInvite(code: String) = _ui.update { it.copy(openAlerts = true, inviteCode = code) }

    fun setInviteCode(code: String) = _ui.update { it.copy(inviteCode = code.take(INVITE_CODE_MAX)) }

    /** Joins with the code from the email. Any account can type it, but only the invited one gets in. */
    fun redeemInvite() {
        val code = _ui.value.inviteCode.trim()
        if (code.isEmpty()) return toast("Introdu codul din email.")
        viewModelScope.launch {
            try {
                repo.redeemInvite(code)
                _ui.update { it.copy(inviteCode = "") }
                refreshNow()
                toast("Te-ai alăturat grupului")
            } catch (e: ApiException) {
                // A wrong code, or one sent to another email address, is the same "not found" for the user.
                if (e.code == "INVITATION_NOT_FOUND") toast("Cod greșit sau trimis către alt email.")
                else if (e.code == "ALREADY_MEMBER") toast("Ești deja membru al grupului.") else handle(e)
            }
        }
    }

    /** Separate as well, so a server without zone routes still shows groups, members and invitations. */
    private suspend fun refreshZones() {
        val id = _ui.value.groupId
        try {
            val zones = if (id != null) repo.zones(id) else emptyList()
            // The group may have changed while the request was running; keep only an answer for the current one.
            _ui.update { if (it.groupId == id) it.copy(zones = zones) else it }
        } catch (e: ApiException) {
            if (e.unauthorized) handle(e)
        }
    }

    /** Separate from the main refresh: a server that has no invitation routes yet must not break groups and members. */
    private suspend fun refreshInvites() {
        try {
            val invites = repo.receivedInvites()
            val group = _ui.value.group
            val sent = if (group != null && group.canInvite) repo.sentInvites(group.id) else emptyList()
            _ui.update { it.copy(invites = invites, sent = sent) }
        } catch (e: ApiException) {
            if (e.unauthorized) handle(e) // anything else keeps the lists as they were
        }
    }

    fun selectGroup(id: String) {
        _ui.update { it.copy(groupId = id, members = emptyList(), sent = emptyList(), zones = emptyList()) }
        refresh()
    }

    // changing

    private fun act(success: String?, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                refreshNow()
                if (success != null) toast(success)
            } catch (e: ApiException) {
                handle(e)
            }
        }
    }

    fun toggleGroup(g: Group) {
        if (g.on) act("Partajarea oprită în ${g.name}") { repo.stopSharing(g.id) }
        // Turning sharing on starts with the shortest quick option; the user then picks a duration.
        else act("Partajare activată în ${g.name}") { repo.startSharing(g.id, DurId.H1, null) }
    }

    fun pickDuration(g: Group, durId: DurId, label: String) = act("Durată trimisă: $label") { repo.startSharing(g.id, durId, null) }

    /** Returns false when the length is outside the allowed range (5 minutes to 7 days). */
    fun applyCustom(g: Group, minutes: Int): Boolean {
        if (minutes !in MIN_CUSTOM_MIN..MAX_CUSTOM_MIN) return false
        act("Durată trimisă: ${lengthText(minutes)}") { repo.startSharing(g.id, DurId.CUSTOM, minutes) }
        return true
    }

    /** There is no "stop everywhere" endpoint, so this revokes each group that is on, one call per group. */
    fun stopAll() {
        val on = _ui.value.groups.filter { it.on }
        act("Partajarea a fost oprită în toate grupurile") { on.forEach { repo.stopSharing(it.id) } }
    }

    /** Returns an error message, or null when the request was sent. */
    fun createGroup(raw: String): String? {
        val name = raw.trim()
        if (name.isEmpty()) return "Scrie un nume pentru grup."
        if (name.length > 100) return "Maximum 100 de caractere."
        act("Grup creat: $name") { repo.createGroup(name) }
        return null
    }

    // members: leave the group or remove someone (SCRUM-14; the backend enforces who may remove whom)

    /** Opens the member list of [g]: everyone in the group with their role, not only the members who share. */
    fun openMembers(g: Group) {
        viewModelScope.launch {
            try {
                val me = _ui.value.myId ?: repo.myUserId()
                val people = repo.people(g.id)
                _ui.update { it.copy(myId = me, people = people) }
            } catch (e: ApiException) {
                handle(e)
            }
        }
    }

    fun closeMembers() = _ui.update { it.copy(people = null) }

    fun removeMember(g: Group, p: Person) = act("${p.name} a fost eliminat din ${g.name}") {
        repo.removeMember(g.id, p.id)
        val people = repo.people(g.id)
        _ui.update { it.copy(people = people) }
    }

    /** Leaving closes the list; the refresh then moves to another group. The owner who is alone deletes the group. */
    fun leaveGroup(g: Group) {
        val me = _ui.value.myId ?: return
        val deletes = g.role == "OWNER"
        act(if (deletes) "Grupul ${g.name} a fost șters" else "Ai părăsit grupul ${g.name}") {
            repo.removeMember(g.id, me)
            _ui.update { it.copy(people = null) }
        }
    }

    /** Returns an error message, or null when the invitation was sent. Owner or admin only; the backend enforces it. */
    fun invite(g: Group, raw: String): String? {
        val email = raw.trim()
        if (!EMAIL.matches(email)) return "Scrie o adresă de email validă."
        act("Invitație trimisă către $email") { repo.invite(g.id, email) }
        return null
    }

    // zones (owner or admin; the backend enforces it)

    /** Returns an error message, or null when the zone was sent. */
    fun createZone(g: Group, form: ZoneForm): String? {
        val z = form.parse() ?: return form.error()
        act("Zonă creată: ${z.name}") { repo.createZone(g.id, z.name, z.latitude, z.longitude, z.radiusM) }
        return null
    }

    /** Returns an error message, or null when the change was sent. */
    fun updateZone(g: Group, zone: Zone, form: ZoneForm): String? {
        val z = form.parse() ?: return form.error()
        act("Zonă actualizată: ${z.name}") { repo.updateZone(g.id, zone.copy(name = z.name, latitude = z.latitude, longitude = z.longitude, radiusM = z.radiusM)) }
        return null
    }

    fun setZoneEnabled(g: Group, zone: Zone, enabled: Boolean) =
        act(if (enabled) "Zona ${zone.name} este activă" else "Zona ${zone.name} este dezactivată") { repo.setZoneEnabled(g.id, zone.id, enabled) }

    fun deleteZone(g: Group, zone: Zone) {
        _ui.update { s -> s.copy(zoneNotify = s.zoneNotify.filterNot { it.startsWith("${zone.id}-") }.toSet()) }
        act("Zona ${zone.name} a fost ștearsă") { repo.deleteZone(g.id, zone.id) }
    }

    /** Accepting joins the group (sharing stays off until the user turns it on); declining only closes the invitation. */
    fun answerInvite(inv: Invite, accept: Boolean) {
        viewModelScope.launch {
            try {
                repo.answerInvite(inv.id, accept)
                refreshNow()
                toast(if (accept) "Te-ai alăturat grupului „${inv.group}”" else "Ai refuzat invitația în „${inv.group}”")
            } catch (e: ApiException) {
                // The shared ALREADY_MEMBER message talks about someone else being invited; here it is the user.
                if (e.code == "ALREADY_MEMBER") toast("Ești deja membru al grupului „${inv.group}”.") else handle(e)
                // Expired, already answered or gone: reload, so the card that can no longer be answered disappears.
                if (e.status == 404 || e.status == 409) refreshNow()
            }
        }
    }

    // not backed by the server yet

    fun toggleZoneNotify(key: String) =
        _ui.update { it.copy(zoneNotify = if (key in it.zoneNotify) it.zoneNotify - key else it.zoneNotify + key) }

    // settings

    fun setElder(on: Boolean) {
        viewModelScope.launch { prefs.setElder(on) }
        toast(if (on) "Mod pentru persoane în vârstă activat" else "Interfața standard a fost restabilită")
    }

    // messages

    fun showMessage(msg: String) = toast(msg)
    fun consumeToast() = _ui.update { it.copy(toast = null) }
    private fun toast(msg: String) = _ui.update { it.copy(toast = msg) }

    private fun handle(e: ApiException) {
        if (e.unauthorized) signOut("Sesiunea a expirat. Autentifică-te din nou.") else toast(message(e))
    }

    companion object {
        fun message(e: ApiException): String = when {
            e.unreachable -> "Nu mă pot conecta la server."
            e.code == "ALREADY_MEMBER" -> "Persoana e deja membră a grupului."
            e.code == "INVITATION_ALREADY_PENDING" -> "Are deja o invitație în așteptare."
            e.code == "INVITATION_EXPIRED" -> "Invitația a expirat. Cere una nouă."
            e.code == "INVITATION_NOT_PENDING" -> "Ai răspuns deja la această invitație."
            e.code == "INVITATION_NOT_FOUND" -> "Invitația nu mai există."
            e.code == "ZONE_NOT_FOUND" -> "Zona nu mai există."
            e.code == "MEMBER_NOT_FOUND" -> "Persoana nu mai face parte din grup."
            e.code == "OWNER_CANNOT_LEAVE" -> "Elimină mai întâi ceilalți membri, apoi poți părăsi grupul."
            e.status == 400 -> "Datele trimise nu sunt valide."
            e.status == 403 -> "Nu ai voie să faci asta."
            e.status == 404 -> "Grupul nu mai există sau nu mai ești membru."
            e.status == 429 -> "Prea multe cereri. Încearcă mai târziu."
            else -> "Eroare de server (${e.code ?: e.status})."
        }

        fun authMessage(e: ApiException): String = when {
            e.unreachable -> "Nu mă pot conecta la server."
            e.status == 401 -> "Email sau parolă greșite."
            e.status == 409 -> "Există deja un cont cu acest email."
            e.status == 400 -> "Emailul sau parola nu sunt valide."
            else -> message(e)
        }

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as CloseCircleApp
                AppViewModel(app.api, app.repository, app.session, app.prefs, notifier = app.notifier, pushToken = app.pushToken)
            }
        }
    }
}

package com.closecircle.app.data

import com.closecircle.app.domain.clockText

enum class DurId(val minutes: Int?) {
    H1(60), H4(240), H8(480), ALWAYS(null), CUSTOM(null)
}

data class Group(
    val id: String,
    val name: String,
    val on: Boolean,
    val durId: DurId,
    val customLabel: String,
    /** Start and end of the current sharing, on the phone's clock; both null-safe for "permanent". */
    val startedAt: Long,
    val endsAt: Long?,
    val members: Int,
    /** The caller's role in this group: OWNER, ADMIN or MEMBER. */
    val role: String? = null,
) {
    val canInvite: Boolean get() = role == "OWNER" || role == "ADMIN"

    /** Creating, editing and deleting zones is also limited to the owner and admins (the backend enforces it). */
    val canManageZones: Boolean get() = canInvite
}

data class Member(
    val id: String,
    val name: String,
    val initials: String,
    val minutesAgo: Int?,
    val accuracy: String,
    /** Position of the last point; null when the member has not uploaded one. */
    val latitude: Double? = null,
    val longitude: Double? = null,
)

/** Someone in a group as the member list shows them: everyone, whether they share or not. [role] is OWNER, ADMIN or MEMBER. */
data class Person(val id: String, val name: String, val role: String)

/**
 * Whether the signed-in user (role [Group.role], id [myId]) may remove [p]. Same rule as the backend, which enforces it:
 * the owner removes anyone, an admin anyone but the owner, a member nobody. Removing yourself is leaving, not this.
 */
fun Group.canRemove(p: Person, myId: String?): Boolean =
    p.id != myId && (role == "OWNER" || (role == "ADMIN" && p.role != "OWNER"))

/** Everyone may leave, except the owner while others remain; the owner who is alone leaves and the group is deleted. */
fun Group.canLeave(memberCount: Int): Boolean = role != "OWNER" || memberCount <= 1

/** An invitation waiting for the signed-in user. [expiresAt] is epoch milliseconds. */
data class Invite(val id: String, val by: String, val group: String, val expiresAt: Long)

/** An invitation the owner or an admin sent from this group. [status] is PENDING, EXPIRED, ACCEPTED, DECLINED or REVOKED. */
data class SentInvite(val id: String, val email: String, val status: String, val expiresAt: Long)

/** A circular zone of the selected group: a center in WGS 84 degrees and a radius in metres. */
data class Zone(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusM: Int,
    val enabled: Boolean,
)

// STOP and EXPIRED are drawn by the Alerte screen but not sent by the backend yet; zone events are.
enum class AlertKind { ARRIVE, LEAVE, STOP, EXPIRED }

data class AlertItem(
    val id: String,
    val kind: AlertKind,
    val who: String,
    val verb: String,
    val what: String,
    val tail: String,
    val meta: String,
    val delayMin: Int,
    /** When it happened (epoch milliseconds): for zone events, when the first point on the new side was recorded. */
    val at: Long = 0,
    val unread: Boolean = false,
    /** The phone uploaded late: the alert came [delayMin] minutes after the event, and [meta] shows both times. */
    val delayed: Boolean = false,
) {
    /** One line for a system notification: "Ana a ajuns la Acasă". */
    val sentence: String get() = who + verb + what + tail
}

/** Shows new alerts outside the app (Android notifications). Replaced by a fake in tests. */
fun interface AlertNotifier {
    fun show(alerts: List<AlertItem>)
}

/**
 * The alert a push message stands for (data keys: notificationId, title, eventAt in epoch milliseconds), or null when
 * it is not one of ours. Same ID as the polled alert, so the system notification is shown once either way.
 */
fun alertFromPush(data: Map<String, String>): AlertItem? {
    val id = data["notificationId"]?.takeIf { it.isNotBlank() } ?: return null
    val title = data["title"]?.takeIf { it.isNotBlank() } ?: return null
    val at = data["eventAt"]?.toLongOrNull() ?: System.currentTimeMillis()
    return AlertItem(id, AlertKind.ARRIVE, who = title, verb = "", what = "", tail = "", meta = clockText(at), delayMin = 0, at = at, unread = true)
}

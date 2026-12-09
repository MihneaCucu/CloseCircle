package com.closecircle.app.data

import com.closecircle.app.data.api.CenterDto
import com.closecircle.app.data.api.CloseCircleApi
import com.closecircle.app.data.api.CreateZoneRequest
import com.closecircle.app.data.api.LatestLocationDto
import com.closecircle.app.data.api.NotificationDto
import com.closecircle.app.data.api.UpdateZoneRequest
import com.closecircle.app.domain.clockText
import com.closecircle.app.domain.durationOf
import com.closecircle.app.domain.initialsOf
import java.time.Instant

private const val MIN_MS = 60_000L

/** Reads and changes sharing through the real API and turns the answers into what the screens show. */
class AppRepository(private val api: CloseCircleApi) {

    suspend fun groups(now: Long): List<Group> {
        val shared = api.mySharing().associateBy { it.groupId }
        return api.groups().map { g ->
            val s = shared[g.groupId]
            if (s == null) {
                Group(g.groupId, g.name, false, DurId.H1, "", now, null, g.memberCount.toInt(), g.myRole)
            } else {
                // Server-side numbers on both sides: remaining time and total length, so the phone clock only anchors "now".
                val total = if (s.expiresAt != null && s.updatedAt != null) {
                    Instant.parse(s.expiresAt).toEpochMilli() - Instant.parse(s.updatedAt).toEpochMilli()
                } else {
                    null
                }
                val endsAt = s.remainingSeconds?.let { now + it * 1000 }
                val (durId, label) = durationOf(if (endsAt == null) null else total)
                Group(g.groupId, g.name, true, durId, label, if (endsAt != null && total != null) endsAt - total else now, endsAt, g.memberCount.toInt(), g.myRole)
            }
        }
    }

    /** Only members who share with you and whom you may see; members who do not share are not returned by the API. */
    suspend fun members(groupId: String, now: Long): List<Member> = api.latestLocations(groupId).map { it.toMember(now) }

    suspend fun receivedInvites(): List<Invite> = api.receivedInvitations().map {
        Invite(it.invitationId, it.invitedBy.displayName, it.groupName, Instant.parse(it.expiresAt).toEpochMilli())
    }

    suspend fun sentInvites(groupId: String): List<SentInvite> = api.sentInvitations(groupId).map {
        SentInvite(it.invitationId, it.email, it.status, Instant.parse(it.expiresAt).toEpochMilli())
    }

    suspend fun invite(groupId: String, email: String) {
        api.invite(groupId, email)
    }

    suspend fun createGroup(name: String) {
        api.createGroup(name)
    }

    suspend fun startSharing(groupId: String, durId: DurId, customMin: Int?) {
        api.startSharing(groupId, if (durId == DurId.CUSTOM) customMin else durId.minutes)
    }

    suspend fun stopSharing(groupId: String) {
        api.stopSharing(groupId)
    }

    suspend fun zones(groupId: String): List<Zone> = api.zones(groupId).map {
        Zone(it.zoneId, it.name, it.center.latitude, it.center.longitude, it.radiusM, it.enabled)
    }

    suspend fun createZone(groupId: String, name: String, latitude: Double, longitude: Double, radiusM: Int) {
        api.createZone(groupId, CreateZoneRequest(name, CenterDto(latitude, longitude), radiusM))
    }

    /** Sends the whole edited zone; the server keeps the ID, the group and who created it. */
    suspend fun updateZone(groupId: String, zone: Zone) {
        api.updateZone(groupId, zone.id, UpdateZoneRequest(zone.name, CenterDto(zone.latitude, zone.longitude), zone.radiusM, zone.enabled))
    }

    suspend fun setZoneEnabled(groupId: String, zoneId: String, enabled: Boolean) {
        api.updateZone(groupId, zoneId, UpdateZoneRequest(enabled = enabled))
    }

    suspend fun deleteZone(groupId: String, zoneId: String) {
        api.deleteZone(groupId, zoneId)
    }

    /**
     * Zone notifications as rows of the Alerte screen, newest first. [groupNames] turns the group ID into a name;
     * types the app does not know yet are left out rather than shown wrong.
     */
    suspend fun alerts(groupNames: Map<String, String>): List<AlertItem> = api.notifications().mapNotNull { it.toAlert(groupNames) }

    suspend fun markAlertRead(id: String) {
        api.markNotificationRead(id)
    }

    private fun NotificationDto.toAlert(groupNames: Map<String, String>): AlertItem? {
        val kind = when (type) {
            "ZONE_ENTRY" -> AlertKind.ARRIVE
            "ZONE_EXIT" -> AlertKind.LEAVE
            else -> return null
        }
        val at = Instant.parse(data.eventAt ?: createdAt).toEpochMilli()
        val group = groupId?.let { groupNames[it] }
        return AlertItem(
            id = notificationId,
            kind = kind,
            who = data.displayName ?: "Un membru",
            verb = if (kind == AlertKind.ARRIVE) " a ajuns la " else " a plecat de la ",
            what = data.zoneName ?: "o zonă",
            tail = "",
            meta = listOfNotNull(clockText(at), group).joinToString(" · "),
            delayMin = 0, // shortcut: the "delayed" mark is T-16; until then every event shows as on time
            at = at,
            unread = readAt == null,
        )
    }

    private fun LatestLocationDto.toMember(now: Long): Member {
        val loc = location
        val minutes = loc?.let { maxOf(0L, (now - Instant.parse(it.recordedAt).toEpochMilli()) / MIN_MS).toInt() }
        val accuracy = loc?.accuracyM?.let { "±${Math.round(it)} m" } ?: "Precizie necunoscută"
        return Member(
            userId, displayName, initialsOf(displayName), minutes, if (loc == null) "Nicio actualizare" else accuracy,
            latitude = loc?.latitude, longitude = loc?.longitude,
        )
    }
}

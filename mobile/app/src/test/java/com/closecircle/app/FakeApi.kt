package com.closecircle.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.closecircle.app.data.TokenStore
import com.closecircle.app.data.api.ApiException
import com.closecircle.app.data.api.AuthResponse
import com.closecircle.app.data.api.CloseCircleApi
import com.closecircle.app.data.api.CreateZoneRequest
import com.closecircle.app.data.api.GroupDto
import com.closecircle.app.data.api.InvitationDto
import com.closecircle.app.data.api.LatestLocationDto
import com.closecircle.app.data.api.LocationDto
import com.closecircle.app.data.api.MemberDto
import com.closecircle.app.data.api.NotificationDto
import com.closecircle.app.data.api.ReceivedInvitationDto
import com.closecircle.app.data.api.SharedGroupDto
import com.closecircle.app.data.api.SharingDto
import com.closecircle.app.data.api.UpdateZoneRequest
import com.closecircle.app.data.api.UserDto
import com.closecircle.app.data.api.ZoneDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** An in-memory DataStore: the file-backed one cannot replace its file on Windows, where developers run these tests. */
class MemoryDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(state.value).also { state.value = it }
}

class MemoryTokenStore(var token: String? = null) : TokenStore {
    override suspend fun read() = token
    override suspend fun write(token: String?) {
        this.token = token
    }
}

/** An in-memory backend: records every call and can be told to fail the next one. */
class FakeApi : CloseCircleApi {
    val calls = mutableListOf<String>()
    var groups = mutableListOf<GroupDto>()
    var shared = mutableListOf<SharedGroupDto>()
    var latest = mutableMapOf<String, List<LatestLocationDto>>()
    var received = mutableListOf<ReceivedInvitationDto>()
    var sent = mutableMapOf<String, List<InvitationDto>>()
    var zones = mutableMapOf<String, MutableList<ZoneDto>>()
    var notifications = mutableListOf<NotificationDto>()
    /** Everyone in each group, by group id. The signed-in user is [myId]. */
    var people = mutableMapOf<String, MutableList<MemberDto>>()
    var myId = "u1"

    /** Fails only the notification list, to prove a server without notification routes does not break the rest. */
    var failNotifications: ApiException? = null
    var failNext: ApiException? = null

    /** Fails only the zone list, to prove a server without zone routes does not break the rest. */
    var failZones: ApiException? = null

    /** Fails only the invitation list, to prove a server without invitation routes does not break the rest. */
    var failReceived: ApiException? = null

    private fun call(name: String) {
        calls += name
        failNext?.let {
            failNext = null
            throw it
        }
    }

    private fun auth(email: String, name: String) = AuthResponse("token-$email", "2026-11-16T22:00:00Z", UserDto("u1", email, name))

    val uploads = mutableListOf<Pair<String, LocationDto>>()

    /** The group whose upload is refused, as when its sharing was just switched off. */
    var refuseUpload: String? = null

    override suspend fun uploadLocation(groupId: String, location: LocationDto) {
        call("upload $groupId")
        if (groupId == refuseUpload) throw ApiException(403, "LOCATION_SHARING_DISABLED")
        uploads += groupId to location
    }

    override suspend fun register(email: String, password: String, displayName: String): AuthResponse {
        call("register $email")
        return auth(email, displayName)
    }

    override suspend fun login(email: String, password: String): AuthResponse {
        call("login $email")
        return auth(email, "Ana")
    }

    override suspend fun groups(): List<GroupDto> {
        call("groups")
        return groups.toList()
    }

    override suspend fun createGroup(name: String): GroupDto {
        call("createGroup $name")
        return GroupDto("g-${groups.size + 1}", name, 1, "OWNER").also { groups += it }
    }

    override suspend fun me(): UserDto {
        call("me")
        return UserDto(myId, "ana@b.ro", "Ana")
    }

    override suspend fun groupMembers(groupId: String): List<MemberDto> {
        call("members $groupId")
        return people[groupId].orEmpty().toList()
    }

    /** Same rules as the backend for what the app can trigger: unknown member 404, owner with others 409. */
    override suspend fun removeMember(groupId: String, userId: String) {
        call("removeMember $groupId $userId")
        val list = people[groupId] ?: throw ApiException(404, "GROUP_NOT_FOUND")
        val target = list.firstOrNull { it.userId == userId } ?: throw ApiException(404, "MEMBER_NOT_FOUND")
        if (userId == myId && target.role == "OWNER" && list.size > 1) throw ApiException(409, "OWNER_CANNOT_LEAVE")
        list.remove(target)
        if (userId == myId) groups.removeAll { it.groupId == groupId }
        else groups.replaceAll { if (it.groupId == groupId) it.copy(memberCount = it.memberCount - 1) else it }
    }

    override suspend fun mySharing(): List<SharedGroupDto> {
        call("mySharing")
        return shared.toList()
    }

    override suspend fun startSharing(groupId: String, durationMinutes: Int?): SharingDto {
        call("start $groupId $durationMinutes")
        val g = groups.first { it.groupId == groupId }
        shared.removeAll { it.groupId == groupId }
        shared += SharedGroupDto(groupId, g.name, null, null, null)
        return SharingDto(groupId, true, true)
    }

    override suspend fun stopSharing(groupId: String): SharingDto {
        call("stop $groupId")
        shared.removeAll { it.groupId == groupId }
        return SharingDto(groupId, false, false)
    }

    override suspend fun latestLocations(groupId: String): List<LatestLocationDto> {
        call("latest $groupId")
        return latest[groupId].orEmpty()
    }

    override suspend fun invite(groupId: String, email: String): InvitationDto {
        call("invite $groupId $email")
        val inv = InvitationDto("i-${sent.values.sumOf { it.size } + 1}", groupId, email, "PENDING", "2026-11-16T09:00:00Z", "2026-11-23T09:00:00Z")
        sent[groupId] = sent[groupId].orEmpty() + inv
        return inv
    }

    override suspend fun sentInvitations(groupId: String): List<InvitationDto> {
        call("sent $groupId")
        return sent[groupId].orEmpty()
    }

    override suspend fun receivedInvitations(): List<ReceivedInvitationDto> {
        call("received")
        failReceived?.let { throw it }
        return received.toList()
    }

    override suspend fun acceptInvitation(invitationId: String) {
        call("accept $invitationId")
        val inv = answer(invitationId)
        groups += GroupDto(inv.groupId, inv.groupName, 2, "MEMBER")
    }

    override suspend fun declineInvitation(invitationId: String) {
        call("decline $invitationId")
        answer(invitationId)
    }

    /** Like the backend: an answered invitation stops waiting, and one that is not waiting cannot be answered. */
    private fun answer(invitationId: String): ReceivedInvitationDto {
        val inv = received.firstOrNull { it.invitationId == invitationId } ?: throw ApiException(404, "INVITATION_NOT_FOUND")
        received.remove(inv)
        return inv
    }

    override suspend fun redeemInvitation(code: String) {
        call("redeem $code")
    }

    override suspend fun registerDevice(fcmToken: String) {
        call("registerDevice $fcmToken")
    }

    override suspend fun unregisterDevice(fcmToken: String) {
        call("unregisterDevice $fcmToken")
    }

    override suspend fun zones(groupId: String): List<ZoneDto> {
        call("zones $groupId")
        failZones?.let { throw it }
        return zones[groupId].orEmpty().toList()
    }

    override suspend fun createZone(groupId: String, request: CreateZoneRequest): ZoneDto {
        call("createZone $groupId ${request.name} ${request.center.latitude},${request.center.longitude} ${request.radiusM}")
        val list = zones.getOrPut(groupId) { mutableListOf() }
        return ZoneDto("z-${list.size + 1}", groupId, request.name, request.center, request.radiusM, request.enabled ?: true).also { list.add(0, it) }
    }

    override suspend fun updateZone(groupId: String, zoneId: String, change: UpdateZoneRequest): ZoneDto {
        call("updateZone $groupId $zoneId")
        val list = zones[groupId] ?: throw ApiException(404, "ZONE_NOT_FOUND")
        val i = list.indexOfFirst { it.zoneId == zoneId }.takeIf { it >= 0 } ?: throw ApiException(404, "ZONE_NOT_FOUND")
        val z = list[i]
        return z.copy(
            name = change.name ?: z.name,
            center = change.center ?: z.center,
            radiusM = change.radiusM ?: z.radiusM,
            enabled = change.enabled ?: z.enabled,
        ).also { list[i] = it }
    }

    override suspend fun notifications(): List<NotificationDto> {
        call("notifications")
        failNotifications?.let { throw it }
        return notifications.toList()
    }

    override suspend fun markNotificationRead(notificationId: String): NotificationDto {
        call("read $notificationId")
        val i = notifications.indexOfFirst { it.notificationId == notificationId }.takeIf { it >= 0 }
            ?: throw ApiException(404, "NOTIFICATION_NOT_FOUND")
        return notifications[i].copy(readAt = notifications[i].readAt ?: "2026-12-09T12:00:00Z").also { notifications[i] = it }
    }

    override suspend fun deleteZone(groupId: String, zoneId: String) {
        call("deleteZone $groupId $zoneId")
        if (zones[groupId]?.removeAll { it.zoneId == zoneId } != true) throw ApiException(404, "ZONE_NOT_FOUND")
    }
}

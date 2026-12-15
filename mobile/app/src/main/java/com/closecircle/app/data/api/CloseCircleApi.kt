package com.closecircle.app.data.api

import kotlinx.serialization.encodeToString

interface CloseCircleApi {
    suspend fun register(email: String, password: String, displayName: String): AuthResponse
    suspend fun login(email: String, password: String): AuthResponse
    suspend fun groups(): List<GroupDto>
    suspend fun createGroup(name: String): GroupDto

    /** The signed-in user; the app needs its id to tell "you" apart in a member list. */
    suspend fun me(): UserDto

    /** Everyone in the group with their role, oldest member first. Any member may read it. */
    suspend fun groupMembers(groupId: String): List<MemberDto>

    /**
     * Removes [userId] from the group; with the caller's own id this is leaving. Throws ApiException with code
     * INSUFFICIENT_ROLE, MEMBER_NOT_FOUND or OWNER_CANNOT_LEAVE (the owner, while other members remain).
     */
    suspend fun removeMember(groupId: String, userId: String)

    /** The groups the caller shares with right now (sharing on and not expired). */
    suspend fun mySharing(): List<SharedGroupDto>

    /** Turns sharing on for one group; [durationMinutes] null means no time limit. */
    suspend fun startSharing(groupId: String, durationMinutes: Int?): SharingDto

    suspend fun stopSharing(groupId: String): SharingDto

    /** Other members the caller may see in this group; members who do not share are not listed. */
    suspend fun latestLocations(groupId: String): List<LatestLocationDto>

    /** Stores the caller's position; refused unless they currently share with the group. */
    suspend fun uploadLocation(groupId: String, location: LocationDto)

    /** Owner or admin only. Throws ApiException with code ALREADY_MEMBER or INVITATION_ALREADY_PENDING on a conflict. */
    suspend fun invite(groupId: String, email: String): InvitationDto

    /** The group's invitations, newest first. Owner or admin only. */
    suspend fun sentInvitations(groupId: String): List<InvitationDto>

    /** Pending invitations sent to the caller's account email. */
    suspend fun receivedInvitations(): List<ReceivedInvitationDto>

    /**
     * Joins the group as a MEMBER. Throws ApiException with code INVITATION_EXPIRED, INVITATION_NOT_PENDING (already
     * answered), INVITATION_NOT_FOUND or ALREADY_MEMBER.
     */
    suspend fun acceptInvitation(invitationId: String)

    /** Closes the invitation without joining. Same error codes as [acceptInvitation], except ALREADY_MEMBER. */
    suspend fun declineInvitation(invitationId: String)

    /** Joins the group with the code from the invitation email. Same error codes as [acceptInvitation]. */
    suspend fun redeemInvitation(code: String)

    /** Tells the server where to push for the signed-in user; safe to repeat. */
    suspend fun registerDevice(fcmToken: String)

    /** Stops pushes to this device for the signed-in user (call before signing out). */
    suspend fun unregisterDevice(fcmToken: String)

    /** The group's zones, newest first. Any member may read them. */
    suspend fun zones(groupId: String): List<ZoneDto>

    /** Owner or admin only. */
    suspend fun createZone(groupId: String, request: CreateZoneRequest): ZoneDto

    /** Owner or admin only; changes only the fields of [change] that are not null. */
    suspend fun updateZone(groupId: String, zoneId: String, change: UpdateZoneRequest): ZoneDto

    /** Owner or admin only. */
    suspend fun deleteZone(groupId: String, zoneId: String)

    /** The caller's notifications, newest first. */
    suspend fun notifications(): List<NotificationDto>

    suspend fun markNotificationRead(notificationId: String): NotificationDto
}

class HttpCloseCircleApi(private val client: ApiClient) : CloseCircleApi {
    private val json get() = client.json

    override suspend fun register(email: String, password: String, displayName: String): AuthResponse =
        client.send("POST", "/api/v1/auth/register", json.encodeToString(RegisterRequest(email, password, displayName))) {
            json.decodeFromString<AuthResponse>(it)
        }

    override suspend fun login(email: String, password: String): AuthResponse =
        client.send("POST", "/api/v1/auth/login", json.encodeToString(LoginRequest(email, password))) {
            json.decodeFromString<AuthResponse>(it)
        }

    // shortcut: first page only (up to 100 groups / members); follow nextCursor when anyone has more
    override suspend fun groups(): List<GroupDto> =
        client.send("GET", "/api/v1/groups?limit=100") { json.decodeFromString<Page<GroupDto>>(it).items }

    override suspend fun createGroup(name: String): GroupDto =
        client.send("POST", "/api/v1/groups", json.encodeToString(CreateGroupRequest(name))) { json.decodeFromString<GroupDto>(it) }

    override suspend fun me(): UserDto =
        client.send("GET", "/api/v1/users/me") { json.decodeFromString<UserDto>(it) }

    // shortcut: first page only (up to 100 members), like groups(); follow nextCursor for bigger groups
    override suspend fun groupMembers(groupId: String): List<MemberDto> =
        client.send("GET", "/api/v1/groups/$groupId/members?limit=100") { json.decodeFromString<Page<MemberDto>>(it).items }

    override suspend fun removeMember(groupId: String, userId: String) =
        client.send("DELETE", "/api/v1/groups/$groupId/members/$userId") { }

    override suspend fun mySharing(): List<SharedGroupDto> =
        client.send("GET", "/api/v1/users/me/sharing") { json.decodeFromString<SharedGroupsDto>(it).items }

    override suspend fun startSharing(groupId: String, durationMinutes: Int?): SharingDto =
        client.send("PUT", "/api/v1/groups/$groupId/me/sharing", json.encodeToString(SharingUpdate(true, true, durationMinutes))) {
            json.decodeFromString<SharingDto>(it)
        }

    override suspend fun stopSharing(groupId: String): SharingDto =
        client.send("DELETE", "/api/v1/groups/$groupId/me/sharing") { json.decodeFromString<SharingDto>(it) }

    override suspend fun latestLocations(groupId: String): List<LatestLocationDto> =
        client.send("GET", "/api/v1/groups/$groupId/locations/latest?limit=100") { json.decodeFromString<Page<LatestLocationDto>>(it).items }

    override suspend fun uploadLocation(groupId: String, location: LocationDto) =
        client.send("POST", "/api/v1/groups/$groupId/locations", json.encodeToString(location)) { }

    override suspend fun invite(groupId: String, email: String): InvitationDto =
        client.send("POST", "/api/v1/groups/$groupId/invitations", json.encodeToString(InviteRequest(email))) { json.decodeFromString<InvitationDto>(it) }

    override suspend fun sentInvitations(groupId: String): List<InvitationDto> =
        client.send("GET", "/api/v1/groups/$groupId/invitations?limit=100") { json.decodeFromString<Page<InvitationDto>>(it).items }

    override suspend fun receivedInvitations(): List<ReceivedInvitationDto> =
        client.send("GET", "/api/v1/invitations?limit=100") { json.decodeFromString<Page<ReceivedInvitationDto>>(it).items }

    // The membership in the response is not needed: the app reloads its groups right after.
    override suspend fun acceptInvitation(invitationId: String) =
        client.send("POST", "/api/v1/invitations/$invitationId/accept") { }

    override suspend fun declineInvitation(invitationId: String) =
        client.send("POST", "/api/v1/invitations/$invitationId/decline") { }

    override suspend fun redeemInvitation(code: String) =
        client.send("POST", "/api/v1/invitations/redeem", json.encodeToString(CodeRequest(code))) { }

    override suspend fun registerDevice(fcmToken: String) =
        client.send("POST", "/api/v1/devices", json.encodeToString(DeviceTokenRequest(fcmToken))) { }

    override suspend fun unregisterDevice(fcmToken: String) =
        client.send("POST", "/api/v1/devices/unregister", json.encodeToString(DeviceTokenRequest(fcmToken))) { }

    // shortcut: first page only (up to 100 zones per group); follow nextCursor if a group ever needs more
    override suspend fun zones(groupId: String): List<ZoneDto> =
        client.send("GET", "/api/v1/groups/$groupId/zones?limit=100") { json.decodeFromString<Page<ZoneDto>>(it).items }

    override suspend fun createZone(groupId: String, request: CreateZoneRequest): ZoneDto =
        client.send("POST", "/api/v1/groups/$groupId/zones", json.encodeToString(request)) { json.decodeFromString<ZoneDto>(it) }

    override suspend fun updateZone(groupId: String, zoneId: String, change: UpdateZoneRequest): ZoneDto =
        client.send("PATCH", "/api/v1/groups/$groupId/zones/$zoneId", json.encodeToString(change)) { json.decodeFromString<ZoneDto>(it) }

    override suspend fun deleteZone(groupId: String, zoneId: String) =
        client.send("DELETE", "/api/v1/groups/$groupId/zones/$zoneId") { }

    // shortcut: the newest 100 only; follow nextCursor when an older history is needed on the phone
    override suspend fun notifications(): List<NotificationDto> =
        client.send("GET", "/api/v1/notifications?limit=100") { json.decodeFromString<Page<NotificationDto>>(it).items }

    override suspend fun markNotificationRead(notificationId: String): NotificationDto =
        client.send("PATCH", "/api/v1/notifications/$notificationId", json.encodeToString(MarkReadRequest(read = true))) {
            json.decodeFromString<NotificationDto>(it)
        }
}

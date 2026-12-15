package com.closecircle.app.data.api

import kotlinx.serialization.Serializable

// Shapes of the backend JSON (docs/api-contract.md and docs/contracts/location-api.openapi.json on dev).
// Responses may gain fields, so decoding ignores unknown ones; requests only send what the contract lists.

@Serializable
data class RegisterRequest(val email: String, val password: String, val displayName: String)

@Serializable
data class LoginRequest(val email: String, val password: String)

@Serializable
data class UserDto(val userId: String, val email: String, val displayName: String)

@Serializable
data class AuthResponse(val accessToken: String, val expiresAt: String, val user: UserDto)

@Serializable
data class GroupDto(val groupId: String, val name: String, val memberCount: Long, val myRole: String? = null)

@Serializable
data class CreateGroupRequest(val name: String)

/** One entry of a group's member list: everyone in the group, whether they share or not. No email. */
@Serializable
data class MemberDto(val userId: String, val displayName: String, val role: String, val joinedAt: String)

@Serializable
data class Page<T>(val items: List<T>, val nextCursor: String? = null)

@Serializable
data class SharingUpdate(val sharingEnabled: Boolean, val shareLiveLocation: Boolean, val durationMinutes: Int? = null)

@Serializable
data class SharingDto(
    val groupId: String,
    val sharingEnabled: Boolean,
    val shareLiveLocation: Boolean,
    val expiresAt: String? = null,
    val updatedAt: String? = null,
)

/** A group the caller currently shares with. [remainingSeconds] is computed by the server, so the phone clock is not trusted. */
@Serializable
data class SharedGroupDto(
    val groupId: String,
    val groupName: String,
    val expiresAt: String? = null,
    val remainingSeconds: Long? = null,
    val updatedAt: String? = null,
)

@Serializable
data class SharedGroupsDto(val items: List<SharedGroupDto>)

@Serializable
data class LocationDto(
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Double? = null,
    val recordedAt: String,
)

@Serializable
data class LatestLocationDto(val userId: String, val displayName: String, val location: LocationDto? = null)

@Serializable
data class ProblemDto(val code: String? = null, val title: String? = null, val detail: String? = null)

@Serializable
data class InviteRequest(val email: String)

/** An invitation as the group's owner or admin sees it. The backend never returns the token. */
@Serializable
data class InvitationDto(
    val invitationId: String,
    val groupId: String,
    val email: String,
    val status: String,
    val createdAt: String,
    val expiresAt: String,
)

@Serializable
data class InviterDto(val userId: String, val displayName: String)

/** An invitation as the invited person sees it. */
@Serializable
data class ReceivedInvitationDto(
    val invitationId: String,
    val groupId: String,
    val groupName: String,
    val invitedBy: InviterDto,
    val status: String,
    val createdAt: String,
    val expiresAt: String,
)

@Serializable
data class CenterDto(val latitude: Double, val longitude: Double)

@Serializable
data class ZoneDto(
    val zoneId: String,
    val groupId: String,
    val name: String,
    val center: CenterDto,
    val radiusM: Int,
    val enabled: Boolean,
    val createdBy: String? = null,
    val createdAt: String? = null,
)

/** `enabled` is left out unless the zone should start disabled; the backend makes new zones active. */
@Serializable
data class CreateZoneRequest(val name: String, val center: CenterDto, val radiusM: Int, val enabled: Boolean? = null)

/** PATCH body: only the fields that are not null are sent (the client's Json drops nulls), so the rest stay as they are. */
@Serializable
data class UpdateZoneRequest(
    val name: String? = null,
    val center: CenterDto? = null,
    val radiusM: Int? = null,
    val enabled: Boolean? = null,
)

/** `data` of a zone event. Optional fields, because other notification types will carry other data. */
@Serializable
data class NotificationDataDto(
    val memberId: String? = null,
    val displayName: String? = null,
    val zoneId: String? = null,
    val zoneName: String? = null,
    val eventAt: String? = null,
    /** Set by the server when the notification was created more than 15 minutes after the event (T-16). */
    val delayed: Boolean? = null,
)

/** A stored notification (docs/api-contract.md, "Notifications"). [type] is ZONE_ENTRY or ZONE_EXIT for now. */
@Serializable
data class NotificationDto(
    val notificationId: String,
    val groupId: String? = null,
    val type: String,
    val createdAt: String,
    val readAt: String? = null,
    val data: NotificationDataDto = NotificationDataDto(),
)

/** No default value on purpose: the client's Json leaves out fields that hold their default, which would send `{}`. */
@Serializable
data class MarkReadRequest(val read: Boolean)

@Serializable
data class CodeRequest(val code: String)

@Serializable
data class DeviceTokenRequest(val fcmToken: String)

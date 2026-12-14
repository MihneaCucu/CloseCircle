package com.closecircle.api.invitation;

import java.time.Instant;
import java.util.UUID;

import com.closecircle.api.group.MemberRole;

/** The membership created by accepting an invitation (the contract's {@code Membership} object). */
public record MembershipResponse(UUID groupId, UUID userId, MemberRole role, Instant joinedAt) {
}

package com.closecircle.api.group;

import java.time.Instant;
import java.util.UUID;

/** One entry of a group's member list (the contract's {@code Member}). The email is never included. */
public record MemberResponse(UUID userId, String displayName, MemberRole role, Instant joinedAt) {
}

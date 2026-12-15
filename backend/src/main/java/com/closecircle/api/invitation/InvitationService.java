package com.closecircle.api.invitation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import com.closecircle.api.error.ApiProblem;
import com.closecircle.api.group.GroupAccess;
import com.closecircle.api.group.MemberRole;
import com.closecircle.api.pagination.KeysetCursor;
import com.closecircle.api.pagination.PageResponse;
import com.closecircle.api.user.User;
import com.closecircle.api.user.UserNotFoundException;
import com.closecircle.api.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvitationService {
    private final InvitationRepository invitations;
    private final UserRepository users;
    private final GroupAccess access;
    private final JdbcTemplate jdbc;
    private final InvitationMailer mailer;
    /**
     * How long an invitation can be answered: {@code closecircle.invitations.lifetime} ({@code INVITATION_LIFETIME}),
     * 72 hours by default as CF-02 requires. Shorter values let the simulator check expiry (SE-07) locally.
     */
    private final Duration lifetime;

    public InvitationService(InvitationRepository invitations, UserRepository users, GroupAccess access,
            JdbcTemplate jdbc, InvitationMailer mailer,
            @Value("${closecircle.invitations.lifetime:72h}") Duration lifetime) {
        if (lifetime == null || lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("closecircle.invitations.lifetime must be a positive duration");
        }
        this.mailer = mailer;
        this.invitations = invitations;
        this.users = users;
        this.access = access;
        this.jdbc = jdbc;
        this.lifetime = lifetime;
    }

    /** An owner or admin invites someone by email. The invitation stays PENDING until it is answered or expires. */
    @Transactional
    public InvitationResponse create(UUID groupId, UUID inviterId, CreateInvitationRequest request) {
        access.requireOwnerOrAdmin(groupId, inviterId);
        String email = request.email();
        if (isMemberEmail(groupId, email)) {
            throw new AlreadyMemberException();
        }
        Instant now = Instant.now();

        // Nothing changes a row's status when it expires, so an old PENDING invitation could still block a new one.
        // Mark this person's expired ones first; then the unique index only sees invitations that are really pending.
        jdbc.update("""
                UPDATE invitations SET status = 'EXPIRED'
                WHERE group_id = ? AND lower(invitee_email) = lower(?) AND status = 'PENDING' AND expires_at <= ?
                """, groupId, email, utc(now));

        String code = InvitationTokens.newToken();
        var invitation = new Invitation(groupId, inviterId, email, InvitationTokens.hash(code), now,
                now.plus(lifetime));
        try {
            invitations.saveAndFlush(invitation);
        } catch (DataIntegrityViolationException e) {
            // V4's unique index: this email already has a pending invitation to this group (also catches races).
            throw new InvitationAlreadyPendingException();
        }
        // Async and best effort: a mail problem never fails the invitation, which is also shown in the app.
        mailer.send(email, users.findById(inviterId).map(User::getDisplayName).orElse("Cineva"),
                jdbc.queryForObject("SELECT name FROM groups WHERE group_id = ?", String.class, groupId),
                InvitationTokens.display(code), invitation.getExpiresAt());
        return new InvitationResponse(invitation.getId(), groupId, email, InvitationStatus.PENDING,
                invitation.getCreatedAt(), invitation.getExpiresAt());
    }

    /**
     * Joins the group with the code from the invitation email. Same rules as {@link #accept}: the invitation must
     * have been sent to the caller's account email, otherwise it is "not found", exactly like an unknown code.
     */
    @Transactional
    public MembershipResponse redeem(String code, UUID userId) {
        UUID invitationId = jdbc.query("SELECT invitation_id FROM invitations WHERE token_hash = ?",
                (row, n) -> row.getObject(1, UUID.class), InvitationTokens.hash(InvitationTokens.normalize(code)))
                .stream().findFirst().orElseThrow(InvitationNotFoundException::new);
        return accept(invitationId, userId);
    }

    /** The group's invitations for its owner/admins, newest first. Shows whether each one is still pending. */
    @Transactional(readOnly = true)
    public PageResponse<InvitationResponse> listForGroup(UUID groupId, UUID callerId, Integer limit, String cursor) {
        access.requireOwnerOrAdmin(groupId, callerId);
        Instant now = Instant.now();
        // A PENDING row past its expiry is reported as EXPIRED, since no background job updates it.
        return page("""
                SELECT i.invitation_id, i.group_id, i.invitee_email, i.created_at, i.expires_at,
                       CASE WHEN i.status = 'PENDING' AND i.expires_at <= ? THEN 'EXPIRED' ELSE i.status END AS status
                FROM invitations i
                WHERE i.group_id = ?
                """, new ArrayList<>(List.of(utc(now), groupId)), limit, cursor,
                (row, n) -> new InvitationResponse(
                        row.getObject("invitation_id", UUID.class),
                        row.getObject("group_id", UUID.class),
                        row.getString("invitee_email"),
                        InvitationStatus.valueOf(row.getString("status")),
                        instant(row, "created_at"),
                        instant(row, "expires_at")),
                InvitationResponse::createdAt, InvitationResponse::invitationId);
    }

    /**
     * Invitations waiting for the caller: PENDING, not expired, sent to their account email (any letter case),
     * for groups they don't already belong to. This is how the invitee "receives" an invitation in the app.
     */
    @Transactional(readOnly = true)
    public PageResponse<ReceivedInvitationResponse> listReceived(UUID userId, Integer limit, String cursor) {
        User user = users.findById(userId).orElseThrow(UserNotFoundException::new);
        Instant now = Instant.now();
        return page("""
                SELECT i.invitation_id, i.group_id, g.name AS group_name, i.invited_by,
                       inviter.display_name AS inviter_name, i.status, i.created_at, i.expires_at
                FROM invitations i
                JOIN groups g ON g.group_id = i.group_id
                JOIN users inviter ON inviter.user_id = i.invited_by
                WHERE lower(i.invitee_email) = lower(?) AND i.status = 'PENDING' AND i.expires_at > ?
                  AND NOT EXISTS (SELECT 1 FROM group_members m WHERE m.group_id = i.group_id AND m.user_id = ?)
                """, new ArrayList<>(List.of(user.getEmail(), utc(now), userId)), limit, cursor,
                (row, n) -> new ReceivedInvitationResponse(
                        row.getObject("invitation_id", UUID.class),
                        row.getObject("group_id", UUID.class),
                        row.getString("group_name"),
                        new ReceivedInvitationResponse.Inviter(row.getObject("invited_by", UUID.class),
                                row.getString("inviter_name")),
                        InvitationStatus.valueOf(row.getString("status")),
                        instant(row, "created_at"),
                        instant(row, "expires_at")),
                ReceivedInvitationResponse::createdAt, ReceivedInvitationResponse::invitationId);
    }

    /**
     * The invitee joins the group as a MEMBER. The membership and the ACCEPTED status are written in one
     * transaction, so there is never one without the other.
     * No sharing settings row is created: the new member's location stays hidden until they turn sharing on.
     */
    @Transactional
    public MembershipResponse accept(UUID invitationId, UUID userId) {
        LockedInvitation invitation = lockOpenInvitation(invitationId, userId);
        // Truncated like the database stores it, so the response shows exactly the stored joined_at.
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        // Inviting an existing member is refused, but the caller could have joined some other way since then.
        int added = jdbc.update("""
                INSERT INTO group_members (group_id, user_id, member_role, joined_at) VALUES (?, ?, 'MEMBER', ?)
                ON CONFLICT (group_id, user_id) DO NOTHING
                """, invitation.groupId(), userId, utc(now));
        if (added == 0) {
            throw new AlreadyMemberException("You are already a member of this group.");
        }
        jdbc.update("UPDATE invitations SET status = 'ACCEPTED', accepted_at = ? WHERE invitation_id = ?",
                utc(now), invitationId);
        return new MembershipResponse(invitation.groupId(), userId, MemberRole.MEMBER, now);
    }

    /** The invitee says no: the invitation is closed as DECLINED and nobody is added to the group. */
    @Transactional
    public void decline(UUID invitationId, UUID userId) {
        lockOpenInvitation(invitationId, userId);
        jdbc.update("UPDATE invitations SET status = 'DECLINED' WHERE invitation_id = ?", invitationId);
    }

    /**
     * Finds the caller's invitation, locks its row until the transaction ends, and checks it can still be answered.
     * The lock puts two answers at the same time (a double tap, or accept and decline together) one after the
     * other: the second one waits, then sees the first one's result and gets INVITATION_NOT_PENDING.
     */
    private LockedInvitation lockOpenInvitation(UUID invitationId, UUID userId) {
        // Joined on the caller's account email (any letter case): someone else's invitation is simply not found,
        // with the same 404 as an unknown id, so nobody can find out which invitations exist.
        List<LockedInvitation> rows = jdbc.query("""
                SELECT i.group_id, i.status, i.expires_at
                FROM invitations i
                JOIN users u ON lower(u.email) = lower(i.invitee_email)
                WHERE i.invitation_id = ? AND u.user_id = ?
                FOR UPDATE OF i
                """, (row, n) -> new LockedInvitation(
                        row.getObject("group_id", UUID.class),
                        InvitationStatus.valueOf(row.getString("status")),
                        instant(row, "expires_at")),
                invitationId, userId);
        if (rows.isEmpty()) {
            throw new InvitationNotFoundException();
        }
        LockedInvitation invitation = rows.get(0);
        // Nothing updates a row when it expires, so a PENDING row past expires_at is expired too
        // (same rule as listReceived: open only while expires_at > now).
        boolean expired = invitation.status() == InvitationStatus.EXPIRED
                || (invitation.status() == InvitationStatus.PENDING && !invitation.expiresAt().isAfter(Instant.now()));
        if (expired) {
            throw new InvitationExpiredException();
        }
        if (invitation.status() != InvitationStatus.PENDING) {
            throw new InvitationNotPendingException();
        }
        return invitation;
    }

    private record LockedInvitation(UUID groupId, InvitationStatus status, Instant expiresAt) {
    }

    /**
     * Runs {@code select} (whose WHERE clause is already open) newest first, one page at a time.
     * Same keyset pagination as the group list: one extra row tells whether another page exists.
     */
    private <T> PageResponse<T> page(String select, List<Object> args, Integer requestedLimit, String encodedCursor,
            RowMapper<T> mapper, Function<T, Instant> createdAt, Function<T, UUID> id) {
        int limit = PageResponse.clampLimit(requestedLimit);
        KeysetCursor after = KeysetCursor.decodeOrNull(encodedCursor);
        var sql = new StringBuilder(select);
        if (after != null) {
            sql.append("  AND (i.created_at, i.invitation_id) < (?, ?)\n");
            args.add(utc(after.createdAt()));
            args.add(after.id());
        }
        sql.append("ORDER BY i.created_at DESC, i.invitation_id DESC LIMIT ?");
        args.add(limit + 1);

        List<T> rows = jdbc.query(sql.toString(), mapper, args.toArray());
        if (rows.size() <= limit) {
            return new PageResponse<>(rows, null);
        }
        List<T> page = List.copyOf(rows.subList(0, limit));
        T last = page.get(limit - 1);
        return new PageResponse<>(page, new KeysetCursor(createdAt.apply(last), id.apply(last)).encode());
    }

    private boolean isMemberEmail(UUID groupId, String email) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM group_members m JOIN users u ON u.user_id = m.user_id
                               WHERE m.group_id = ? AND lower(u.email) = lower(?))
                """, Boolean.class, groupId, email));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }

    static class AlreadyMemberException extends ApiProblem {
        AlreadyMemberException() {
            this("A member of this group already uses this email address.");
        }

        AlreadyMemberException(String detail) {
            super(HttpStatus.CONFLICT, "ALREADY_MEMBER", "Already a member", detail);
        }
    }

    static class InvitationNotFoundException extends ApiProblem {
        InvitationNotFoundException() {
            super(HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND", "Invitation not found",
                    "The invitation does not exist or was not sent to you.");
        }
    }

    static class InvitationExpiredException extends ApiProblem {
        InvitationExpiredException() {
            super(HttpStatus.CONFLICT, "INVITATION_EXPIRED", "Invitation expired",
                    "This invitation has expired. Ask for a new one.");
        }
    }

    static class InvitationNotPendingException extends ApiProblem {
        InvitationNotPendingException() {
            super(HttpStatus.CONFLICT, "INVITATION_NOT_PENDING", "Invitation already answered",
                    "This invitation was already accepted, declined or cancelled.");
        }
    }

    static class InvitationAlreadyPendingException extends ApiProblem {
        InvitationAlreadyPendingException() {
            super(HttpStatus.CONFLICT, "INVITATION_ALREADY_PENDING", "Invitation already pending",
                    "This email address already has a pending invitation to this group.");
        }
    }
}

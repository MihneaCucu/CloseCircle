package com.closecircle.api.group;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.closecircle.api.error.ApiProblem;
import com.closecircle.api.pagination.KeysetCursor;
import com.closecircle.api.pagination.PageResponse;
import com.closecircle.api.user.UserNotFoundException;
import com.closecircle.api.user.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GroupService {
    private final GroupRepository groups;
    private final GroupMemberRepository members;
    private final UserRepository users;
    private final GroupAccess access;
    private final JdbcTemplate jdbc;

    public GroupService(GroupRepository groups, GroupMemberRepository members, UserRepository users,
            GroupAccess access, JdbcTemplate jdbc) {
        this.groups = groups;
        this.members = members;
        this.users = users;
        this.access = access;
        this.jdbc = jdbc;
    }

    /**
     * Creates the group and makes the creator its OWNER. Both rows are written in one transaction:
     * if the membership insert fails, the group is rolled back too, so there is never a group without an owner.
     */
    @Transactional
    public GroupResponse create(UUID userId, CreateGroupRequest request) {
        // The token can outlive its account; fail with a clear 404 instead of a foreign-key error.
        if (!users.existsById(userId)) {
            throw new UserNotFoundException();
        }
        Instant now = Instant.now();
        Group group = groups.saveAndFlush(new Group(request.name(), userId, now));
        members.save(new GroupMember(group.getId(), userId, MemberRole.OWNER, now));
        return new GroupResponse(group.getId(), group.getName(), group.getCreatedBy(), group.getCreatedAt(),
                MemberRole.OWNER, 1);
    }

    /**
     * Groups the user belongs to, newest first, with the user's role and each group's member count.
     * Plain SQL because it joins, counts and pages in one query.
     */
    @Transactional(readOnly = true)
    public PageResponse<GroupResponse> listForUser(UUID userId, Integer requestedLimit, String cursor) {
        int limit = PageResponse.clampLimit(requestedLimit);
        KeysetCursor after = KeysetCursor.decodeOrNull(cursor);

        var sql = new StringBuilder("""
                SELECT g.group_id, g.name, g.created_by, g.created_at, m.member_role,
                       (SELECT count(*) FROM group_members c WHERE c.group_id = g.group_id) AS member_count
                FROM groups g
                JOIN group_members m ON m.group_id = g.group_id AND m.user_id = ?
                """);
        List<Object> args = new ArrayList<>(List.of(userId));
        if (after != null) {
            // Row comparison: everything strictly after the last item of the previous page.
            sql.append("WHERE (g.created_at, g.group_id) < (?, ?)\n");
            args.add(OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC));
            args.add(after.id());
        }
        sql.append("ORDER BY g.created_at DESC, g.group_id DESC LIMIT ?");
        // Ask for one extra row: if it comes back, there is another page.
        args.add(limit + 1);

        List<GroupResponse> rows = jdbc.query(sql.toString(), GroupService::toResponse, args.toArray());
        if (rows.size() <= limit) {
            return new PageResponse<>(rows, null);
        }
        List<GroupResponse> page = rows.subList(0, limit);
        GroupResponse last = page.get(limit - 1);
        return new PageResponse<>(List.copyOf(page), new KeysetCursor(last.createdAt(), last.groupId()).encode());
    }

    /**
     * The group's members, oldest first, for any member of the group. Same keyset pagination as the group list,
     * but ascending: the cursor holds the last member's (joinedAt, userId).
     */
    @Transactional(readOnly = true)
    public PageResponse<MemberResponse> listMembers(UUID groupId, UUID callerId, Integer requestedLimit,
            String cursor) {
        access.requireMember(groupId, callerId);
        int limit = PageResponse.clampLimit(requestedLimit);
        KeysetCursor after = KeysetCursor.decodeOrNull(cursor);

        var sql = new StringBuilder("""
                SELECT m.user_id, u.display_name, m.member_role, m.joined_at
                FROM group_members m
                JOIN users u ON u.user_id = m.user_id
                WHERE m.group_id = ?
                """);
        List<Object> args = new ArrayList<>(List.of(groupId));
        if (after != null) {
            sql.append("  AND (m.joined_at, m.user_id) > (?, ?)\n");
            args.add(OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC));
            args.add(after.id());
        }
        sql.append("ORDER BY m.joined_at, m.user_id LIMIT ?");
        args.add(limit + 1);

        List<MemberResponse> rows = jdbc.query(sql.toString(), (row, n) -> new MemberResponse(
                row.getObject("user_id", UUID.class),
                row.getString("display_name"),
                MemberRole.valueOf(row.getString("member_role")),
                row.getObject("joined_at", OffsetDateTime.class).toInstant()), args.toArray());
        if (rows.size() <= limit) {
            return new PageResponse<>(rows, null);
        }
        List<MemberResponse> page = rows.subList(0, limit);
        MemberResponse last = page.get(limit - 1);
        return new PageResponse<>(List.copyOf(page), new KeysetCursor(last.joinedAt(), last.userId()).encode());
    }

    /**
     * Removes {@code targetId} from the group. When the target is the caller, this is leaving the group.
     * OWNER may remove anyone; ADMIN may remove admins and members but not the OWNER; MEMBER may only leave.
     * The owner can leave only as the last member, and then the whole group is deleted.
     * Deleting the membership row also deletes, through the database's ON DELETE CASCADE, the member's sharing
     * settings, location history and zone presence in this group: they stop seeing and being seen at once.
     */
    @Transactional
    public void removeMember(UUID groupId, UUID callerId, UUID targetId) {
        // Roles never change after joining (there is no role-change route yet), so reading them unlocked is safe.
        MemberRole callerRole = access.requireMember(groupId, callerId);
        boolean leaving = callerId.equals(targetId);
        if (leaving && callerRole == MemberRole.OWNER) {
            ownerLeaves(groupId);
            return;
        }
        // Locks the target's row: of two removals at the same time, the second waits, then finds no row (404).
        // Location uploads and sharing changes lock this row too, so none of them runs halfway through a removal.
        List<MemberRole> target = jdbc.query("""
                SELECT member_role FROM group_members WHERE group_id = ? AND user_id = ? FOR UPDATE
                """, (row, n) -> MemberRole.valueOf(row.getString("member_role")), groupId, targetId);
        if (target.isEmpty()) {
            throw new MemberNotFoundException();
        }
        if (!leaving) {
            if (callerRole == MemberRole.MEMBER) {
                throw new GroupAccess.InsufficientRoleException(
                        "Only the group's owner or an admin can remove members.");
            }
            if (target.get(0) == MemberRole.OWNER) {
                throw new GroupAccess.InsufficientRoleException("The group's owner cannot be removed.");
            }
        }
        jdbc.update("DELETE FROM group_members WHERE group_id = ? AND user_id = ?", groupId, targetId);
    }

    /**
     * The owner may leave only as the group's last member; the group is then deleted, and with it (ON DELETE
     * CASCADE) its zones, its invitations and the owner's sharing settings and locations in it.
     */
    private void ownerLeaves(UUID groupId) {
        // Lock order: the group's invitations first, then the group row. Accepting an invitation locks the
        // invitation and then needs the group row (its new membership checks the group's foreign key), so taking
        // them in the same order means the two can never wait on each other forever (a deadlock).
        // A pending invitation being accepted right now either finishes first (and then the owner is no longer
        // alone: 409), or waits and then finds its invitation deleted with the group (404).
        jdbc.query("SELECT invitation_id FROM invitations WHERE group_id = ? FOR UPDATE",
                (row, n) -> row.getObject("invitation_id", UUID.class), groupId);
        // While this lock is held, nobody can join: adding a membership row has to wait for the group row.
        jdbc.query("SELECT group_id FROM groups WHERE group_id = ? FOR UPDATE",
                (row, n) -> row.getObject("group_id", UUID.class), groupId);
        Long members = jdbc.queryForObject("SELECT count(*) FROM group_members WHERE group_id = ?", Long.class,
                groupId);
        if (members != null && members > 1) {
            throw new OwnerCannotLeaveException();
        }
        jdbc.update("DELETE FROM groups WHERE group_id = ?", groupId);
    }

    private static GroupResponse toResponse(ResultSet row, int rowNumber) throws SQLException {
        return new GroupResponse(
                row.getObject("group_id", UUID.class),
                row.getString("name"),
                row.getObject("created_by", UUID.class),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                MemberRole.valueOf(row.getString("member_role")),
                row.getLong("member_count"));
    }

    static class MemberNotFoundException extends ApiProblem {
        MemberNotFoundException() {
            super(HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "Member not found",
                    "This user is not a member of the group.");
        }
    }

    static class OwnerCannotLeaveException extends ApiProblem {
        OwnerCannotLeaveException() {
            super(HttpStatus.CONFLICT, "OWNER_CANNOT_LEAVE", "Owner cannot leave",
                    "The owner can leave only as the last member. Remove the other members first.");
        }
    }
}

-- SCRUM-13: the invitee can decline an invitation. A declined invitation is closed
-- and the invitee is not added to the group. V4's one-pending-per-email index only
-- covers PENDING rows, so the group can invite the same person again later.
ALTER TABLE invitations DROP CONSTRAINT invitations_status_ck;
ALTER TABLE invitations ADD CONSTRAINT invitations_status_ck
    CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'REVOKED', 'EXPIRED'));

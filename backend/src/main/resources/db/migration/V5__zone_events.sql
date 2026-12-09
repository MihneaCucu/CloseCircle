-- SCRUM-24 (T-13): arrival/departure notifications.

-- Where each member is, per zone, as confirmed by the anti-oscillation rule (docs/notification-analysis.md, section 5):
-- a side (INSIDE/OUTSIDE) becomes confirmed after 2 consecutive accepted points on it. confirmed_state is NULL until
-- the first confirmation, which only sets the baseline and notifies nobody. version counts confirmed changes and
-- makes the notification dedupe key unique per transition.
CREATE TABLE zone_presence (
    zone_id UUID NOT NULL REFERENCES zones(zone_id) ON DELETE CASCADE,
    group_id UUID NOT NULL,
    user_id UUID NOT NULL,
    confirmed_state VARCHAR(7),
    candidate_state VARCHAR(7),
    candidate_count INTEGER NOT NULL DEFAULT 0,
    candidate_since TIMESTAMPTZ,
    last_recorded_at TIMESTAMPTZ NOT NULL,
    version INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (zone_id, user_id),
    CONSTRAINT zone_presence_member_fk FOREIGN KEY (group_id, user_id)
        REFERENCES group_members(group_id, user_id) ON DELETE CASCADE,
    CONSTRAINT zone_presence_confirmed_ck CHECK (confirmed_state IN ('INSIDE', 'OUTSIDE')),
    CONSTRAINT zone_presence_candidate_ck CHECK (
        (candidate_state IS NULL AND candidate_count = 0 AND candidate_since IS NULL)
        OR (candidate_state IN ('INSIDE', 'OUTSIDE') AND candidate_count > 0 AND candidate_since IS NOT NULL)),
    CONSTRAINT zone_presence_version_ck CHECK (version >= 0)
);

-- The same event is stored at most once per recipient, even if an upload is processed twice.
ALTER TABLE notifications ADD COLUMN dedupe_key VARCHAR(200);
ALTER TABLE notifications ADD CONSTRAINT notifications_recipient_dedupe_uq UNIQUE (recipient_user_id, dedupe_key);

-- Keyset pagination of a user's notifications, newest first.
CREATE INDEX notifications_recipient_created_idx ON notifications (recipient_user_id, created_at DESC, notification_id DESC);

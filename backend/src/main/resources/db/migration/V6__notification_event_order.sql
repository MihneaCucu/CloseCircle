-- SCRUM-25 (T-16): delayed notifications and the order of events.

-- When the event really happened (for zone events, the first point on the new side was recorded). A notification
-- can be created long after that, when a phone uploads late; lists are ordered by this, not by created_at.
ALTER TABLE notifications ADD COLUMN event_at TIMESTAMPTZ;
UPDATE notifications
SET event_at = COALESCE((payload ->> 'eventAt')::timestamptz, created_at);
ALTER TABLE notifications ALTER COLUMN event_at SET NOT NULL;
-- A notification with no separate event time (future types) is ordered by when it was created.
ALTER TABLE notifications ALTER COLUMN event_at SET DEFAULT now();

-- Insertion order, to break ties between events with the same time: a point that leaves one zone and enters
-- another gives both events the same event_at, and the exit is stored first.
ALTER TABLE notifications ADD COLUMN seq BIGINT GENERATED ALWAYS AS IDENTITY;
ALTER TABLE notifications ADD CONSTRAINT notifications_seq_uq UNIQUE (seq);

DROP INDEX notifications_recipient_created_idx;
CREATE INDEX notifications_recipient_event_idx ON notifications (recipient_user_id, event_at DESC, seq DESC);

-- FCM registration tokens, one row per device. A token belongs to one user at a time: registering it again
-- under another account (shared phone) moves it. Removed on logout or when FCM reports it as dead.
CREATE TABLE device_tokens (
    fcm_token  text PRIMARY KEY,
    user_id    uuid NOT NULL REFERENCES users (user_id) ON DELETE CASCADE,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT device_tokens_len_ck CHECK (length(fcm_token) BETWEEN 20 AND 4096)
);
CREATE INDEX device_tokens_user_idx ON device_tokens (user_id);

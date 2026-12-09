package com.closecircle.api.notification;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;

import com.closecircle.api.error.ApiProblem;
import org.springframework.http.HttpStatus;

/**
 * Position of the last notification on a page. Notifications are ordered by when the event happened and then by
 * insertion order ({@code seq}), not by (createdAt, id) like the other lists, so they need their own cursor.
 * Clients receive it as an opaque string, exactly like the other cursors.
 */
record NotificationCursor(Instant eventAt, long seq) {
    // PostgreSQL's timestamptz range; anything outside it would make the query fail instead of giving a 400.
    private static final Instant MIN_TIME = Instant.parse("-4713-11-24T00:00:00Z");
    private static final Instant END_TIME = Instant.parse("+294277-01-01T00:00:00Z");
    private static final int MAX_LENGTH = 200;

    String encode() {
        String raw = eventAt + "|" + seq;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Null for the first page; anything we did not issue is a 400. */
    static NotificationCursor decodeOrNull(String encoded) {
        if (encoded == null) {
            return null;
        }
        if (encoded.length() > MAX_LENGTH) {
            throw new InvalidCursorException();
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            int separator = raw.indexOf('|');
            if (separator < 0) {
                throw new InvalidCursorException();
            }
            Instant eventAt = Instant.parse(raw.substring(0, separator));
            String rawSeq = raw.substring(separator + 1);
            long seq = Long.parseLong(rawSeq);
            if (eventAt.isBefore(MIN_TIME) || !eventAt.isBefore(END_TIME) || eventAt.getNano() % 1000 != 0
                    || seq < 1 || !Long.toString(seq).equals(rawSeq)) {
                throw new InvalidCursorException();
            }
            return new NotificationCursor(eventAt, seq);
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new InvalidCursorException();
        }
    }

    static class InvalidCursorException extends ApiProblem {
        InvalidCursorException() {
            super(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "Invalid cursor",
                    "The cursor is not valid. Pass back the nextCursor value unchanged.");
        }
    }
}

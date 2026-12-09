package com.closecircle.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import org.junit.jupiter.api.Test;

class NotificationRulesTest {
    private static final Instant EVENT = Instant.parse("2026-12-09T07:40:00Z");

    @Test
    void delayedMeansMoreThanFifteenMinutesAfterTheEvent() {
        assertThat(NotificationService.isDelayed(EVENT, EVENT)).isFalse();
        assertThat(NotificationService.isDelayed(EVENT, EVENT.plusSeconds(15 * 60))).isFalse();
        assertThat(NotificationService.isDelayed(EVENT, EVENT.plusSeconds(15 * 60).plusNanos(1_000))).isTrue();
        assertThat(NotificationService.isDelayed(EVENT, EVENT.plusSeconds(30 * 60))).isTrue();
    }

    @Test
    void theCursorRoundTripsAndRejectsAnythingElse() {
        var cursor = new NotificationCursor(Instant.parse("2026-12-09T07:40:00.123456Z"), 42);
        assertThat(NotificationCursor.decodeOrNull(cursor.encode())).isEqualTo(cursor);
        assertThat(NotificationCursor.decodeOrNull(null)).isNull();

        for (String raw : new String[] {"nope", "2026-12-09T07:40:00Z", "2026-12-09T07:40:00Z|0",
                "2026-12-09T07:40:00Z|-1", "2026-12-09T07:40:00Z|007", "2026-12-09T07:40:00Z|x",
                "2026-12-09T07:40:00.000000001Z|1", "+300000-01-01T00:00:00Z|1"}) {
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
            assertThatThrownBy(() -> NotificationCursor.decodeOrNull(encoded))
                    .as(raw).isInstanceOf(NotificationCursor.InvalidCursorException.class);
        }
        assertThatThrownBy(() -> NotificationCursor.decodeOrNull("%%%"))
                .isInstanceOf(NotificationCursor.InvalidCursorException.class);
        assertThatThrownBy(() -> NotificationCursor.decodeOrNull("a".repeat(201)))
                .isInstanceOf(NotificationCursor.InvalidCursorException.class);
    }
}

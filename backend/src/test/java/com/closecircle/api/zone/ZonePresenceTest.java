package com.closecircle.api.zone;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import com.closecircle.api.zone.ZonePresence.Side;
import org.junit.jupiter.api.Test;

class ZonePresenceTest {
    private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");

    private static Instant min(int minutes) {
        return T0.plusSeconds(60L * minutes);
    }

    /** Applies the points in order and returns the last step. */
    private static ZonePresence.Step run(ZonePresence start, Side... sides) {
        ZonePresence p = start;
        ZonePresence.Step step = null;
        int t = 1;
        for (Side side : sides) {
            step = p.apply(side, min(t++));
            p = step.next();
        }
        return step;
    }

    private static ZonePresence outsideConfirmed() {
        return ZonePresence.first(Side.OUTSIDE, T0).apply(Side.OUTSIDE, min(0).plusSeconds(1)).next();
    }

    @Test
    void theFirstConfirmationOnlySetsTheBaseline() {
        var first = ZonePresence.first(Side.INSIDE, T0);
        assertThat(first.confirmed()).isNull();
        var step = first.apply(Side.INSIDE, min(1));
        assertThat(step.event()).isNull();
        assertThat(step.next().confirmed()).isEqualTo(Side.INSIDE);
        assertThat(step.next().version()).isEqualTo(1);
    }

    @Test
    void anEntryNeedsTwoConsecutivePointsInside() {
        ZonePresence p = outsideConfirmed();
        var one = p.apply(Side.INSIDE, min(5));
        assertThat(one.event()).isNull();
        assertThat(one.next().confirmed()).isEqualTo(Side.OUTSIDE);

        var two = one.next().apply(Side.INSIDE, min(6));
        assertThat(two.event()).isEqualTo(new ZonePresence.Event(Side.INSIDE, min(5), 2));
        assertThat(two.next().confirmed()).isEqualTo(Side.INSIDE);
        assertThat(two.next().candidate()).isNull();
    }

    @Test
    void anExitIsConfirmedTheSameWay() {
        ZonePresence inside = run(outsideConfirmed(), Side.INSIDE, Side.INSIDE).next();
        var step = inside.apply(Side.OUTSIDE, min(10));
        assertThat(step.event()).isNull();
        step = step.next().apply(Side.OUTSIDE, min(11));
        assertThat(step.event()).isEqualTo(new ZonePresence.Event(Side.OUTSIDE, min(10), 3));
    }

    @Test
    void goingBackAndForthAtTheBorderNotifiesNobody() {
        ZonePresence p = outsideConfirmed();
        var step = run(p, Side.INSIDE, Side.OUTSIDE, Side.INSIDE, Side.OUTSIDE, Side.INSIDE, Side.OUTSIDE);
        assertThat(step.event()).isNull();
        assertThat(step.next().confirmed()).isEqualTo(Side.OUTSIDE);
        assertThat(step.next().candidate()).isNull();
        assertThat(step.next().version()).isEqualTo(p.version());
    }

    @Test
    void aPointNotNewerThanTheLastOneChangesNothing() {
        ZonePresence p = outsideConfirmed().apply(Side.INSIDE, min(5)).next();
        assertThat(p.apply(Side.INSIDE, min(5)).next()).isEqualTo(p);
        assertThat(p.apply(Side.INSIDE, min(4))).isEqualTo(new ZonePresence.Step(p, null));
    }

    @Test
    void stayingOnTheConfirmedSideKeepsEverythingButTheTime() {
        ZonePresence p = outsideConfirmed();
        var next = p.apply(Side.OUTSIDE, min(3)).next();
        assertThat(next.confirmed()).isEqualTo(Side.OUTSIDE);
        assertThat(next.lastRecordedAt()).isEqualTo(min(3));
        assertThat(next.version()).isEqualTo(p.version());
    }
}

package com.closecircle.api.zone;

import java.time.Instant;

/**
 * One member's position relative to one zone, as stored in {@code zone_presence}.
 * Implements the anti-oscillation rule from docs/notification-analysis.md (CF-22, SE-08): a member is only
 * considered to have entered or left after {@value #CONFIRMING_POINTS} consecutive points on the new side,
 * so a member standing on the border does not produce a notification for every point.
 *
 * @param confirmed      the confirmed side, or null before the first confirmation
 * @param candidate      the side the latest points suggest, while it differs from {@code confirmed}
 * @param candidateCount how many consecutive points were on {@code candidate}
 * @param candidateSince when the first of those points was recorded: the best estimate of when the change happened
 * @param lastRecordedAt the newest point that was taken into account
 * @param version        how many changes were confirmed; makes each transition's dedupe key unique
 */
public record ZonePresence(Side confirmed, Side candidate, int candidateCount, Instant candidateSince,
                           Instant lastRecordedAt, int version) {

    public enum Side { INSIDE, OUTSIDE }

    /** Two points rather than "two minutes": with no background job, time alone never triggers anything. */
    static final int CONFIRMING_POINTS = 2;

    /** What one new point did. {@code event} is null unless a change was confirmed against an earlier state. */
    public record Step(ZonePresence next, Event event) { }

    /** A confirmed entry or exit. {@code at} is when the first point on the new side was recorded. */
    public record Event(Side side, Instant at, int version) { }

    /** The first point ever seen for this member and zone. */
    static ZonePresence first(Side side, Instant recordedAt) {
        return new ZonePresence(null, side, 1, recordedAt, recordedAt, 0);
    }

    /**
     * Applies a point recorded at {@code recordedAt}. A point that is not newer than the last one taken into
     * account changes nothing: late uploads must not move the state backwards (SE-02; T-16 handles them further).
     */
    Step apply(Side side, Instant recordedAt) {
        if (!recordedAt.isAfter(lastRecordedAt)) {
            return new Step(this, null);
        }
        if (side == confirmed) {
            // Back on the confirmed side: whatever looked like a change was noise at the border.
            return new Step(new ZonePresence(confirmed, null, 0, null, recordedAt, version), null);
        }
        if (side != candidate) {
            return new Step(new ZonePresence(confirmed, side, 1, recordedAt, recordedAt, version), null);
        }
        int count = candidateCount + 1;
        if (count < CONFIRMING_POINTS) {
            return new Step(new ZonePresence(confirmed, candidate, count, candidateSince, recordedAt, version), null);
        }
        var next = new ZonePresence(side, null, 0, null, recordedAt, version + 1);
        // The first confirmation only sets the baseline: the member may have been there before the zone existed.
        Event event = confirmed == null ? null : new Event(side, candidateSince, next.version());
        return new Step(next, event);
    }
}

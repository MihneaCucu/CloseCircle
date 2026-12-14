package com.closecircle.api.simulator;

/**
 * The scenarios the local simulator knows how to play (docs/simulator.md). Each one exercises a requirement or an
 * exceptional scenario from the requirements document; SE-06 and SE-07 are not movement scenarios and are checked
 * by the simulator's verification instead.
 */
public enum ScenarioType {
    /** Several members moving around at the same time. */
    WALK,
    /** A member walks into a zone and out again: one arrival and one departure (CF-22). */
    ZONE_CROSSING,
    /** A member keeps crossing the zone border: no repeated notifications (SE-08). */
    BORDER_OSCILLATION,
    /** Points of 1200 m accuracy near the border: no arrival or departure (SE-05, CF-16). */
    POOR_ACCURACY,
    /** The device goes offline, stores its points and sends them in order on reconnecting (SE-01, CF-18). */
    CONNECTION_LOSS,
    /** An older point arrives after a newer one and must not replace it (SE-02, CF-15). */
    DELAYED_UPDATES,
    /** Sharing is revoked while an arrival is not yet confirmed (SE-03, CF-25). */
    REVOCATION,
    /** Temporary sharing expires while the member is inside a zone (SE-04, CF-09). */
    TEMPORARY_EXPIRY
}

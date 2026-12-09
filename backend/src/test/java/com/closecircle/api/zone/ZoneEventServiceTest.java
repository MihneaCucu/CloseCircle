package com.closecircle.api.zone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class ZoneEventServiceTest {
    @Test
    void distanceIsMeasuredInMetres() {
        assertThat(ZoneEventService.distanceM(44.4268, 26.1025, 44.4268, 26.1025)).isZero();
        // One thousandth of a degree of latitude is about 111 m everywhere.
        assertThat(ZoneEventService.distanceM(44.0, 26.0, 44.001, 26.0)).isCloseTo(111.2, within(0.5));
        // Bucharest to Cluj-Napoca, about 324 km in a straight line.
        assertThat(ZoneEventService.distanceM(44.4268, 26.1025, 46.7712, 23.6236)).isCloseTo(324_000, within(3_000.0));
        // Antipodes: half the Earth's circumference.
        assertThat(ZoneEventService.distanceM(0, 0, 0, 180)).isCloseTo(20_015_087, within(1_000.0));
    }
}

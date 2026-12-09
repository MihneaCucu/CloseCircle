package com.closecircle.app

import com.closecircle.app.data.Zone
import com.closecircle.app.domain.GeoPoint
import com.closecircle.app.domain.ZoneForm
import com.closecircle.app.domain.ZoneInput
import com.closecircle.app.domain.boundsAround
import com.closecircle.app.domain.northOf
import com.closecircle.app.domain.radiusFromSlider
import com.closecircle.app.domain.radiusText
import com.closecircle.app.domain.sliderFromRadius
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoneFormTest {
    private fun error(name: String = "Acasă", lat: Double? = 44.43, lon: Double? = 26.1, radius: Int = 150) =
        ZoneForm(name, lat, lon, radius).error()

    @Test
    fun aValidFormIsTrimmedAndParsed() {
        assertEquals(ZoneInput("Acasă", 44.4268, 26.1025, 150), ZoneForm("  Acasă ", 44.4268, 26.1025, 150).parse())
    }

    @Test
    fun aCenterMustBeChosenOnTheMap() {
        val form = ZoneForm("Acasă")
        assertFalse(form.hasCenter)
        assertEquals("Alege centrul zonei: atinge harta sau trage punctul.", form.error())
        assertNull(form.parse())
        assertTrue(form.copy(latitude = 44.0, longitude = 26.0).hasCenter)
    }

    @Test
    fun theRangesMatchTheBackend() {
        assertNull(error(lat = -90.0, lon = 180.0, radius = 10))
        assertNull(error(lat = 90.0, lon = -180.0, radius = 100_000))
        assertNull(error(name = "ș".repeat(100)))
        assertEquals("Numele poate avea maximum 100 de caractere.", error(name = "x".repeat(101)))
        assertEquals("Scrie un nume pentru zonă.", error(name = "   "))
        assertEquals("Centrul zonei nu este valid.", error(lat = 90.1))
        assertEquals("Centrul zonei nu este valid.", error(lon = Double.NaN))
        assertEquals("Raza trebuie să fie între 10 m și 100 km.", error(radius = 9))
        assertEquals("Raza trebuie să fie între 10 m și 100 km.", error(radius = 100_001))
    }

    @Test
    fun formsArePrefilledForEditingAndForANewZone() {
        assertEquals(ZoneForm("Acasă", 44.4268, 26.1025, 150), ZoneForm.of(Zone("z1", "Acasă", 44.4268, 26.1025, 150, true)))
        assertEquals(ZoneForm("", 44.5, 26.0, 150), ZoneForm.new(44.5, 26.0))
        assertEquals(ZoneForm("", null, null, 150), ZoneForm.new(null, null))
    }

    @Test
    fun theSliderCoversTheWholeRangeWithRoundNumbers() {
        assertEquals(10, radiusFromSlider(0f))
        assertEquals(100_000, radiusFromSlider(1f))
        assertEquals(10, radiusFromSlider(-1f))
        assertEquals(100_000, radiusFromSlider(2f))
        assertEquals(1_000, radiusFromSlider(0.5f))
        (0..100).map { radiusFromSlider(it / 100f) }.forEach { r ->
            val step = when {
                r < 100 -> 5
                r < 1_000 -> 10
                r < 10_000 -> 50
                else -> 500
            }
            assertEquals("$r is not a round number", 0, r % step)
        }
        // Moving the slider never makes the radius smaller.
        val values = (0..100).map { radiusFromSlider(it / 100f) }
        assertEquals(values.sorted(), values)
    }

    @Test
    fun aSavedRadiusPutsTheSliderBackWhereItWas() {
        assertEquals(0f, sliderFromRadius(10), 0.0001f)
        assertEquals(1f, sliderFromRadius(100_000), 0.0001f)
        assertEquals(0.5f, sliderFromRadius(1_000), 0.0001f)
        assertEquals(0f, sliderFromRadius(1), 0.0001f)
        for (r in listOf(10, 150, 300, 1_000, 2_500, 40_000, 100_000)) {
            assertEquals(r, radiusFromSlider(sliderFromRadius(r)))
        }
    }

    @Test
    fun radiusTextSwitchesToKilometresForLargeZones() {
        assertEquals("150 m", radiusText(150))
        assertEquals("999 m", radiusText(999))
        assertEquals("1 km", radiusText(1_000))
        assertEquals("1,5 km", radiusText(1_500))
        assertEquals("100 km", radiusText(100_000))
    }

    @Test
    fun theBoxAroundAZoneIsAboutTwiceTheRadiusWide() {
        val b = boundsAround(GeoPoint(0.0, 0.0), 1_000)
        assertEquals(0.008983, b.north, 0.00001)
        assertEquals(-0.008983, b.south, 0.00001)
        assertEquals(0.008983, b.east, 0.00001)
        // Further north a degree of longitude is shorter, so the box is wider in degrees.
        val north = boundsAround(GeoPoint(60.0, 0.0), 1_000)
        assertEquals(0.017966, north.east, 0.0001)
        // Never past the poles or the date line.
        val edge = boundsAround(GeoPoint(89.999, 179.999), 100_000)
        assertEquals(90.0, edge.north, 0.0)
        assertEquals(180.0, edge.east, 0.0)
        assertEquals(44.0 + 1_000 / 111_320.0, northOf(GeoPoint(44.0, 26.0), 1_000).lat, 1e-9)
    }
}

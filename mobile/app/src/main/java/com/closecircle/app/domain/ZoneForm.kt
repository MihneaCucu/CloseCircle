package com.closecircle.app.domain

import com.closecircle.app.data.Zone
import java.util.Locale
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

const val MIN_ZONE_RADIUS_M = 10 // same range as the backend and the database
const val MAX_ZONE_RADIUS_M = 100_000
const val MAX_ZONE_NAME_CHARS = 100
const val NEW_ZONE_RADIUS_M = 150

/** Metres in one degree of latitude (and of longitude at the equator); close enough for drawing a zone. */
private const val METRES_PER_DEGREE = 111_320.0

/** A zone the form checked: ready to send to the backend. */
data class ZoneInput(val name: String, val latitude: Double, val longitude: Double, val radiusM: Int)

/**
 * The zone editor's state: the typed name, the center chosen on the map (null until one is chosen) and the radius.
 * Checked here with the backend's rules, so the user gets a Romanian message without a round trip;
 * the backend still validates everything again.
 */
data class ZoneForm(
    val name: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusM: Int = NEW_ZONE_RADIUS_M,
) {
    val hasCenter: Boolean get() = latitude != null && longitude != null

    /** The first problem, in Romanian, or null when the form can be sent. */
    fun error(): String? {
        val trimmed = name.trim()
        return when {
            trimmed.isEmpty() -> "Scrie un nume pentru zonă."
            trimmed.codePointCount(0, trimmed.length) > MAX_ZONE_NAME_CHARS -> "Numele poate avea maximum $MAX_ZONE_NAME_CHARS de caractere."
            latitude == null || longitude == null -> "Alege centrul zonei: atinge harta sau trage punctul."
            !latitude.isFinite() || latitude !in -90.0..90.0 || !longitude.isFinite() || longitude !in -180.0..180.0 -> "Centrul zonei nu este valid."
            radiusM !in MIN_ZONE_RADIUS_M..MAX_ZONE_RADIUS_M -> "Raza trebuie să fie între $MIN_ZONE_RADIUS_M m și ${radiusText(MAX_ZONE_RADIUS_M)}."
            else -> null
        }
    }

    fun parse(): ZoneInput? = if (error() == null) ZoneInput(name.trim(), latitude!!, longitude!!, radiusM) else null

    companion object {
        /** Prefilled with the zone being edited. */
        fun of(z: Zone) = ZoneForm(z.name, z.latitude, z.longitude, z.radiusM)

        /** A new zone, centered on [latitude]/[longitude] when the caller knows a sensible point. */
        fun new(latitude: Double?, longitude: Double?) = ZoneForm(latitude = latitude, longitude = longitude)
    }
}

/*
 * The radius slider runs from 0 to 1 on a logarithmic scale, so 10 m to 100 m gets as much room as 10 km to 100 km:
 * small zones (a house, a school) can be set precisely and a city is still reachable.
 */

fun radiusFromSlider(position: Float): Int {
    val t = position.coerceIn(0f, 1f).toDouble()
    val exact = MIN_ZONE_RADIUS_M * (MAX_ZONE_RADIUS_M.toDouble() / MIN_ZONE_RADIUS_M).pow(t)
    return roundRadius(exact).coerceIn(MIN_ZONE_RADIUS_M, MAX_ZONE_RADIUS_M)
}

fun sliderFromRadius(radiusM: Int): Float {
    val r = radiusM.coerceIn(MIN_ZONE_RADIUS_M, MAX_ZONE_RADIUS_M).toDouble()
    return (log10(r / MIN_ZONE_RADIUS_M) / log10(MAX_ZONE_RADIUS_M.toDouble() / MIN_ZONE_RADIUS_M)).toFloat()
}

/** Round numbers that fit the size: 5 m steps under 100 m, then 10 m, 50 m and 500 m. */
private fun roundRadius(metres: Double): Int {
    val step = when {
        metres < 100 -> 5
        metres < 1_000 -> 10
        metres < 10_000 -> 50
        else -> 500
    }
    return ((metres / step).roundToInt() * step)
}

/** "150 m", "1,5 km", "10 km": kilometres only for display; the API always uses metres. */
fun radiusText(radiusM: Int): String = if (radiusM < 1_000) "$radiusM m" else {
    val km = String.format(Locale.ROOT, "%.1f", radiusM / 1_000.0).removeSuffix(".0").replace('.', ',')
    "$km km"
}

/** The box around a circle zone, for fitting the camera to it. */
fun boundsAround(center: GeoPoint, radiusM: Int): MapFrame.Bounds {
    val dLat = radiusM / METRES_PER_DEGREE
    val dLon = radiusM / (METRES_PER_DEGREE * cos(Math.toRadians(center.lat)).coerceAtLeast(0.01))
    return MapFrame.Bounds(
        (center.lat - dLat).coerceAtLeast(-90.0), (center.lon - dLon).coerceAtLeast(-180.0),
        (center.lat + dLat).coerceAtMost(90.0), (center.lon + dLon).coerceAtMost(180.0),
    )
}

/** A point [radiusM] metres north of [center], used to measure the circle's size on screen. */
fun northOf(center: GeoPoint, radiusM: Int) = GeoPoint((center.lat + radiusM / METRES_PER_DEGREE).coerceAtMost(90.0), center.lon)

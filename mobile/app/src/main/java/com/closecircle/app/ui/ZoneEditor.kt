package com.closecircle.app.ui

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.closecircle.app.domain.GeoPoint
import com.closecircle.app.domain.MAX_ZONE_NAME_CHARS
import com.closecircle.app.domain.ZoneForm
import com.closecircle.app.domain.boundsAround
import com.closecircle.app.domain.northOf
import com.closecircle.app.domain.radiusFromSlider
import com.closecircle.app.domain.radiusText
import com.closecircle.app.domain.sliderFromRadius
import com.closecircle.app.ui.theme.Cc
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap

private const val PIN_DP = 28
private const val FIT_PADDING_DP = 56
private const val CLOSE_UP_ZOOM = 12.0 // tapping a zoomed-out map also zooms in, so the circle is visible

/**
 * Full-screen zone editor: the center is a pin on the map that the user drags (or moves by tapping the map),
 * the radius is a slider, and the circle is drawn live around the pin.
 * [onSave] returns an error message to show, or null when the zone was sent.
 */
@Composable
fun ZoneEditor(title: String, action: String, initial: ZoneForm, onDismiss: () -> Unit, onSave: (ZoneForm) -> String?) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val c = Cc.colors
        val density = LocalDensity.current
        val mapView = rememberMapView()
        var form by remember { mutableStateOf(initial) }
        var error by remember { mutableStateOf<String?>(null) }
        var map by remember { mutableStateOf<MapLibreMap?>(null) }
        // Where the pin and the circle are on screen, in pixels; recomputed whenever the camera or the zone moves.
        var pinPx by remember { mutableStateOf<Offset?>(null) }
        var radiusPx by remember { mutableFloatStateOf(0f) }

        fun project() {
            val m = map
            val lat = form.latitude
            val lon = form.longitude
            if (m == null || lat == null || lon == null) {
                pinPx = null
                return
            }
            val center = m.projection.toScreenLocation(LatLng(lat, lon))
            val north = northOf(GeoPoint(lat, lon), form.radiusM)
            val edge = m.projection.toScreenLocation(LatLng(north.lat, north.lon))
            pinPx = Offset(center.x, center.y)
            radiusPx = abs(center.y - edge.y)
        }

        fun fitCircle(animate: Boolean) {
            val m = map ?: return
            val lat = form.latitude ?: return
            val lon = form.longitude ?: return
            val b = boundsAround(GeoPoint(lat, lon), form.radiusM)
            val pad = with(density) { FIT_PADDING_DP.dp.roundToPx() }
            val update = CameraUpdateFactory.newLatLngBounds(
                LatLngBounds.Builder().include(LatLng(b.south, b.west)).include(LatLng(b.north, b.east)).build(), pad,
            )
            if (animate) m.animateCamera(update, 400) else m.moveCamera(update)
        }

        fun moveCenterTo(point: LatLng) {
            val p = point.wrap()
            form = form.copy(latitude = p.latitude, longitude = p.longitude)
            error = null
            project()
        }

        // First camera: the zone being edited, or the suggested center, or all of Romania until the user picks a place.
        LaunchedEffect(map) {
            if (map != null && form.hasCenter) fitCircle(animate = false)
            project()
        }
        LaunchedEffect(map, form.latitude, form.longitude, form.radiusM) { project() }

        Surface(Modifier.fillMaxSize(), color = c.bg) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onDismiss) { Text("Anulează", color = c.text) }
                    Text(title, Modifier.weight(1f), color = c.text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                    TextButton({
                        error = onSave(form)
                        if (error == null) onDismiss()
                    }) { Text(action, color = c.accentFg, fontWeight = FontWeight.Bold) }
                }
                OutlinedTextField(
                    form.name, { form = form.copy(name = it.take(MAX_ZONE_NAME_CHARS)); error = null },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true, label = { Text("Nume (ex. Acasă, Școala)") },
                )

                Box(Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp)) {
                    AndroidView(
                        factory = {
                            mapView.also { view ->
                                view.load { m ->
                                    m.uiSettings.isRotateGesturesEnabled = false
                                    m.addOnCameraMoveListener { project() }
                                    m.addOnCameraIdleListener { project() }
                                    m.addOnMapClickListener { point ->
                                        moveCenterTo(point)
                                        if (m.cameraPosition.zoom < CLOSE_UP_ZOOM) fitCircle(animate = true)
                                        true
                                    }
                                    map = m
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    // The circle: drawn over the map, never catches touches, so the map can still be panned and zoomed.
                    pinPx?.let { p ->
                        Canvas(Modifier.fillMaxSize()) {
                            drawCircle(c.accent.copy(alpha = 0.15f), radiusPx, p)
                            drawCircle(c.accent, radiusPx, p, style = Stroke(2.dp.toPx()))
                        }
                    }

                    // The pin: drag it to move the center.
                    pinPx?.let { p ->
                        val half = with(density) { (PIN_DP / 2).dp.toPx() }
                        Box(
                            Modifier
                                .offset { IntOffset((p.x - half).roundToInt(), (p.y - half).roundToInt()) }
                                .size(PIN_DP.dp)
                                .shadow(4.dp, CircleShape)
                                .clip(CircleShape)
                                .background(c.accent)
                                .border(4.dp, Color.White, CircleShape)
                                .pointerInput(map) {
                                    val m = map ?: return@pointerInput
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        val from = pinPx ?: return@detectDragGestures
                                        val to = from + drag
                                        moveCenterTo(m.projection.fromScreenLocation(PointF(to.x, to.y)))
                                    }
                                },
                        )
                    }

                    Text(
                        if (form.hasCenter) "Trage punctul sau atinge harta ca să muți centrul" else "Atinge harta ca să alegi centrul zonei",
                        Modifier.align(Alignment.TopCenter).padding(12.dp).clip(RoundedCornerShape(12.dp))
                            .background(c.surface.copy(alpha = 0.92f)).padding(horizontal = 12.dp, vertical = 8.dp),
                        color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "© OpenFreeMap · © OpenStreetMap",
                        Modifier.align(Alignment.BottomEnd).padding(6.dp).background(c.surface.copy(alpha = 0.8f)).padding(horizontal = 4.dp),
                        color = c.muted, fontSize = 10.sp,
                    )
                }

                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Rază", Modifier.weight(1f), color = c.text, fontWeight = FontWeight.SemiBold)
                        Text(radiusText(form.radiusM), color = c.text, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = sliderFromRadius(form.radiusM),
                        onValueChange = { form = form.copy(radiusM = radiusFromSlider(it)); error = null },
                        // Zoom so the whole circle stays visible, or so a small one does not shrink to a dot.
                        onValueChangeFinished = {
                            val side = min(mapView.width, mapView.height).toFloat()
                            if (side > 0 && (radiusPx * 2 > side * 0.9f || radiusPx * 2 < side * 0.15f)) fitCircle(animate = true)
                        },
                        colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                    )
                    error?.let { Text(it, color = c.red, fontSize = 13.sp) }
                }
            }
        }
    }
}

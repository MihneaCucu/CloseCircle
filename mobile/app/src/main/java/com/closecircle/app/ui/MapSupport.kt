package com.closecircle.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

// shortcut: OpenFreeMap's hosted "positron" style (light, few labels, OpenStreetMap data, no key) is a development
// choice; self-host or pick a paid provider before real traffic. The visible credit is drawn by each screen.
const val MAP_STYLE = "https://tiles.openfreemap.org/styles/positron"

/** Romania, shown until there is a better place to look at. */
val DEFAULT_CAMERA: CameraPosition = CameraPosition.Builder().target(LatLng(45.9, 25.0)).zoom(5.0).build()

/** A MapLibre view that follows the screen's lifecycle and is destroyed when it leaves the composition. */
@Composable
fun rememberMapView(): MapView {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context) }
    DisposableEffect(lifecycle, mapView) {
        var destroyed = false
        // A new observer is replayed every event up to the current state, so a map opened later (in a dialog) catches up.
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_CREATE -> mapView.onCreate(null)
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> if (!destroyed) { destroyed = true; mapView.onDestroy() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!destroyed) {
                destroyed = true
                mapView.onPause()
                mapView.onStop()
                mapView.onDestroy()
            }
        }
    }
    return mapView
}

/** Plain map: no logo, attribution or compass (the screen draws the credit), then the style, then [onReady]. */
fun MapView.load(onReady: (MapLibreMap) -> Unit) = getMapAsync { m ->
    m.uiSettings.isAttributionEnabled = false
    m.uiSettings.isLogoEnabled = false
    m.uiSettings.isCompassEnabled = false
    m.cameraPosition = DEFAULT_CAMERA
    m.setStyle(Style.Builder().fromUri(MAP_STYLE)) { onReady(m) }
}

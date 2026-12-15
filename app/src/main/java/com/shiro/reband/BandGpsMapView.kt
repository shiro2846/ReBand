@file:Suppress("FunctionName")

package com.shiro.reband

import android.graphics.drawable.GradientDrawable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.shiro.reband.ui.theme.*
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import kotlin.math.abs

enum class GpsMapColorMode(val label: String) {
    ROUTE("Route"),
    PACE("Pace"),
    HEART_RATE("Heart Rate")
}

@Composable
fun BandGpsMapCard(
    trackpoints: List<WorkoutTrackpointEntity>,
    isMetric: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val validPoints = remember(trackpoints) {
        trackpoints.filter {
            val lat = it.latitude
            val lon = it.longitude
            lat != null && lon != null &&
                lat in -90.0..90.0 && lon in -180.0..180.0 &&
                !(abs(lat) < 0.0001 && abs(lon) < 0.0001)
        }
    }
    if (validPoints.isEmpty()) return

    var colorMode by remember { mutableStateOf(GpsMapColorMode.ROUTE) }
    var recenterTrigger by remember { mutableIntStateOf(0) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    LaunchedEffect(Unit) {
        Configuration.getInstance().userAgentValue = context.packageName
    }

    DisposableEffect(mapViewRef) {
        val mv = mapViewRef
        mv?.onResume()
        onDispose {
            mv?.onPause()
            mv?.onDetach()
        }
    }

    FluentCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "GPS Route Map (OpenStreetMap)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = EnvoyTextPrimary
                )
                IconButton(
                    onClick = { recenterTrigger++ },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.Default.MyLocation,
                        contentDescription = "Fit Route",
                        tint = EnvoyPrimaryLight,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GpsMapColorMode.entries.forEach { mode ->
                    FilterChip(
                        selected = colorMode == mode,
                        onClick = { colorMode = mode },
                        label = { Text(mode.label) }
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(250.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF1A1D24))
            ) {
                AndroidView(
                    factory = { ctx ->
                        MapView(ctx).apply {
                            setTileSource(TileSourceFactory.MAPNIK)
                            setMultiTouchControls(true)
                            isTilesScaledToDpi = true
                            mapViewRef = this
                        }
                    },
                    update = { mapView ->
                        renderRouteOnOsmMap(
                            mapView = mapView,
                            points = validPoints,
                            colorMode = colorMode,
                            isMetric = isMetric,
                            recenterKey = recenterTrigger
                        )
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            Text(
                text = "© OpenStreetMap contributors · ${validPoints.size} GPS points",
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextSecondary
            )
        }
    }
}

private fun renderRouteOnOsmMap(
    mapView: MapView,
    points: List<WorkoutTrackpointEntity>,
    colorMode: GpsMapColorMode,
    isMetric: Boolean,
    recenterKey: Int
) {
    mapView.overlays.clear()

    val geoPoints = points.map { GeoPoint(it.latitude!!, it.longitude!!) }

    if (geoPoints.size >= 2) {
        if (colorMode == GpsMapColorMode.ROUTE) {
            val line = Polyline(mapView).apply {
                setPoints(geoPoints)
                outlinePaint.color = android.graphics.Color.parseColor("#00B9F2")
                outlinePaint.strokeWidth = 10f
            }
            mapView.overlays.add(line)
        } else {
            // Color each segment by pace (speedMps) or heartRate
            for (i in 0 until points.lastIndex) {
                val p1 = points[i]
                val p2 = points[i + 1]
                val segColor = when (colorMode) {
                    GpsMapColorMode.PACE -> colorForSpeed(p1.speedMps)
                    GpsMapColorMode.HEART_RATE -> colorForHeartRate(p1.heartRateBpm)
                    else -> android.graphics.Color.parseColor("#00B9F2")
                }
                val seg = Polyline(mapView).apply {
                    setPoints(listOf(geoPoints[i], geoPoints[i + 1]))
                    outlinePaint.color = segColor
                    outlinePaint.strokeWidth = 10f
                }
                mapView.overlays.add(seg)
            }
        }
    }

    // Start marker (green dot)
    val startMarker = Marker(mapView).apply {
        position = geoPoints.first()
        title = "Start"
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        icon = createDotDrawable(android.graphics.Color.parseColor("#39BF6F"), 26)
    }
    mapView.overlays.add(startMarker)

    // Finish marker (red dot)
    if (geoPoints.size > 1) {
        val endMarker = Marker(mapView).apply {
            position = geoPoints.last()
            title = "Finish"
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = createDotDrawable(android.graphics.Color.parseColor("#E74856"), 26)
        }
        mapView.overlays.add(endMarker)
    }

    // Fit camera to bounding box
    mapView.post {
        if (geoPoints.size == 1) {
            mapView.controller.setZoom(16.0)
            mapView.controller.setCenter(geoPoints.first())
        } else {
            val minLat = geoPoints.minOf { it.latitude }
            val maxLat = geoPoints.maxOf { it.latitude }
            val minLon = geoPoints.minOf { it.longitude }
            val maxLon = geoPoints.maxOf { it.longitude }
            val latPad = ((maxLat - minLat) * 0.15).coerceAtLeast(0.001)
            val lonPad = ((maxLon - minLon) * 0.15).coerceAtLeast(0.001)
            val box = BoundingBox(maxLat + latPad, maxLon + lonPad, minLat - latPad, minLon - lonPad)
            mapView.zoomToBoundingBox(box, false)
        }
        mapView.invalidate()
    }
    // Keep recenterKey referenced so Compose triggers update on recenter click
    @Suppress("UNUSED_EXPRESSION")
    recenterKey
}

private fun createDotDrawable(fillColor: Int, sizePx: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
        setStroke(4, android.graphics.Color.WHITE)
        setSize(sizePx, sizePx)
    }

private fun colorForSpeed(speedMps: Double?): Int {
    val s = speedMps ?: return android.graphics.Color.parseColor("#00B9F2")
    return when {
        s >= 3.6 -> android.graphics.Color.parseColor("#39BF6F") // fast
        s >= 2.5 -> android.graphics.Color.parseColor("#F79B16") // moderate
        else -> android.graphics.Color.parseColor("#E74856")     // slow
    }
}

private fun colorForHeartRate(hr: Int?): Int {
    val bpm = hr ?: return android.graphics.Color.parseColor("#00B9F2")
    return when {
        bpm >= 165 -> android.graphics.Color.parseColor("#E74856")
        bpm >= 145 -> android.graphics.Color.parseColor("#F79B16")
        bpm >= 120 -> android.graphics.Color.parseColor("#39BF6F")
        else -> android.graphics.Color.parseColor("#00B9F2")
    }
}

@Composable
fun GpsEphemerisCard(viewModel: BandViewModel) {
    val isConnected by viewModel.isConnected.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val settings by viewModel.gpsEphemerisSettings.collectAsState()
    val validity by viewModel.gpsEphemerisValidity.collectAsState()
    val status by viewModel.gpsEphemerisStatus.collectAsState()
    val isSyncing by viewModel.isSyncingEphemeris.collectAsState()

    if (bandClass == BandClass.CARGO) return

    var urlInput by remember(settings.sourceUrl) { mutableStateOf(settings.sourceUrl) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importGpsEphemerisFromUri(uri)
    }

    val state = validity?.stateAt() ?: if (settings.lastValidUntilMillis > 0L) {
        GpsEphemerisValidity(0L, settings.lastValidUntilMillis).stateAt()
    } else GpsEphemerisState.UNKNOWN

    val badgeColor = when (state) {
        GpsEphemerisState.VALID -> Color(0xFF39BF6F)
        GpsEphemerisState.EXPIRING_SOON -> Color(0xFFF79B16)
        GpsEphemerisState.EXPIRED -> Color(0xFFE74856)
        GpsEphemerisState.UNKNOWN -> EnvoyPrimaryLight
    }

    FluentCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.SatelliteAlt, contentDescription = null, tint = EnvoyPrimaryLight, modifier = Modifier.size(20.dp))
                    Text("GPS Ephemeris (A-GPS)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                }
                FluentStatusBadge(text = state.label, accent = badgeColor)
            }

            val validUntil = validity?.validUntilMillis ?: settings.lastValidUntilMillis
            val subText = if (validUntil > 0L) {
                val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(validUntil))
                "Valid until $fmt · speeds up Band 2 GPS satellite lock."
            } else {
                "Upload binary A-GPS ephemeris (.ee / .bin) from a URL or file for faster Band 2 GPS lock."
            }
            Text(subText, style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Ephemeris HTTPS URL (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.checkGpsEphemerisValidity() },
                    enabled = isConnected && !isSyncing,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Check")
                }
                Button(
                    onClick = { viewModel.syncGpsEphemerisFromUrl(urlInput) },
                    enabled = isConnected && !isSyncing && urlInput.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Sync URL")
                }
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    enabled = isConnected && !isSyncing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("File")
                }
            }

            OutlinedButton(
                onClick = { viewModel.dumpEFlashSlot3() },
                enabled = isConnected && !isSyncing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Dump EFlash Slot 3 (0x006000 & 0x02C000)")
            }

            OutlinedButton(
                onClick = { viewModel.dumpFullEFlashSlots() },
                enabled = isConnected && !isSyncing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Dump Full EFlash Slots (0x000000..0xB7FFFF)")
            }

            if (!status.isNullOrBlank()) {
                Text(status!!, style = MaterialTheme.typography.labelSmall, color = EnvoyPrimaryLight)
            }
        }
    }
}

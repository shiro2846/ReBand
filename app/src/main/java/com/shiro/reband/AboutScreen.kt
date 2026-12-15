@file:Suppress("FunctionName")

package com.shiro.reband

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shiro.reband.ui.theme.*

data class WallpaperAttribution(
    val title: String,
    val author: String,
    val url: String,
    val drawableResId: Int,
    val description: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var showLicensesScreen by remember { mutableStateOf(false) }

    if (showLicensesScreen) {
        LicensesScreen(onBack = { showLicensesScreen = false })
        return
    }
    val scrollState = rememberScrollState()

    val wallAttributions = listOf(
        WallpaperAttribution(
            title = "Abstract Layered Waves in Soft Colors",
            author = "Mahmoud Ramadan",
            url = "https://www.pexels.com/photo/abstract-layered-waves-in-soft-colors-31622984/",
            drawableResId = R.drawable.wallpaper_preset_1,
            description = "Gentle pastel gradients and layered undulating waveforms."
        ),
        WallpaperAttribution(
            title = "City Buildings Near Body of Water",
            author = "Mack Kamp",
            url = "https://www.pexels.com/photo/city-buildings-near-body-of-water-1449455/",
            drawableResId = R.drawable.wallpaper_preset_2,
            description = "High-contrast nighttime cityscape reflecting across deep water."
        ),
        WallpaperAttribution(
            title = "Colorful Abstract Digital Gradient Art",
            author = "Oleg Gamulinskii",
            url = "https://www.pexels.com/photo/colorful-abstract-digital-gradient-art-with-geometric-shapes-28771043/",
            drawableResId = R.drawable.wallpaper_preset_3,
            description = "Vibrant cybernetic geometric gradient digital artwork."
        ),
        WallpaperAttribution(
            title = "White and Black Cat on White Textile",
            author = "Fatih Turan",
            url = "https://www.pexels.com/photo/white-and-black-cat-on-white-textile-12907810/",
            drawableResId = R.drawable.wallpaper_preset_4,
            description = "Cozy black and white cat resting on textured white fabric."
        )
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "About & Open Source",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = FluentIcons.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = EnvoyBackground
                )
            )
        },
        containerColor = EnvoyBackground,
        modifier = modifier.fillMaxSize()
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ── 1. App Identity Hero Card ────────────────────────────────────
            FluentAcrylicContainer(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .background(EnvoyPrimary.copy(alpha = 0.22f), RoundedCornerShape(18.dp))
                            .border(BorderStroke(1.dp, EnvoyPrimary.copy(alpha = 0.45f)), RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = FluentIcons.Watch,
                            contentDescription = null,
                            tint = EnvoyPrimaryLight,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    Text(
                        text = "ReBand",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Box(
                        modifier = Modifier
                            .background(EnvoyPrimary.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "Version 1.0 (Band 1 & Band 2)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyPrimaryLight
                        )
                    }

                    Text(
                        text = "Independent, cloudless Android companion application engineered for Microsoft Band 1 & Band 2. " +
                                "Bypasses defunct cloud infrastructure to provide local device provisioning, live sensor streaming, " +
                                "sleep staging, GPS ephemeris sync, and custom Me Tile wallpaper & layout customization.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            // ── 2. Preset Wallpapers & Artist Credits ────────────────────────
            FluentAcrylicContainer(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(FluentIcons.Palette, null, tint = EnvoyPrimaryLight, modifier = Modifier.size(20.dp))
                        Text(
                            "Preset Wallpapers & Credits",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Text(
                        text = "The preset wallpapers in the Appearance tab are high-resolution open source photographs from Pexels, " +
                                "licensed under the Pexels License (free to use for personal and commercial projects without modification restrictions). " +
                                "We gratefully attribute each artist below:",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary,
                        lineHeight = 18.sp
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        wallAttributions.forEach { item ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(FluentAcrylicCard)
                                    .border(BorderStroke(1.dp, FluentStrokeSubtle), RoundedCornerShape(10.dp))
                                    .clickable {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(item.url))
                                        context.startActivity(intent)
                                    }
                                    .padding(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Image(
                                        painter = painterResource(id = item.drawableResId),
                                        contentDescription = item.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .border(BorderStroke(1.dp, FluentStrokeCard), RoundedCornerShape(8.dp))
                                    )

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "Photo by ${item.author} · Pexels",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = EnvoyDistance
                                        )
                                        Text(
                                            text = item.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontSize = 11.sp,
                                            color = EnvoyTextSecondary,
                                            maxLines = 2
                                        )
                                    }

                                    Icon(
                                        FluentIcons.ChevronRight,
                                        contentDescription = "Open Link",
                                        tint = EnvoyTextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ── 3. Dedicated Licenses & Attributions Section ─────────────────
            FluentAcrylicContainer(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showLicensesScreen = true }
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(FluentIcons.Folder, null, tint = EnvoyPrimaryLight, modifier = Modifier.size(22.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            "Licenses & Attributions",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            "Open-source libraries, data sources, fonts, icons & protocol references",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                    }
                    Icon(
                        FluentIcons.ChevronRight,
                        contentDescription = "Open Licenses",
                        tint = EnvoyTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // ── 4. Legal & Trademark Notice ──────────────────────────────────
            FluentAcrylicContainer(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Legal & Trademarks",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextSecondary
                    )
                    Text(
                        text = "ReBand is open-source software licensed under the MIT License.\n\n" +
                                "Microsoft, Microsoft Band, Microsoft Health, and related marks are trademarks of Microsoft Corporation. " +
                                "This project is an independent open source software utility and is not affiliated with, endorsed by, " +
                                "or sponsored by Microsoft Corporation.",
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = EnvoyTextMuted,
                        lineHeight = 16.sp
                    )
                }
            }

            Spacer(Modifier.height(30.dp))
        }
    }
}

private data class LicenseEntry(
    val name: String,
    val flair: String,
    val author: String,
    val license: String,
    val description: String,
    val sourceUrl: String,
    val licenseAsset: String? = null,
    val customLicenseText: String? = null
)

@Composable
private fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var selectedEntry by remember { mutableStateOf<LicenseEntry?>(null) }

    val libraryEntries = remember {
        listOf(
            LicenseEntry(
                name = "Android Jetpack, Compose & Room",
                flair = "UI & Storage",
                author = "The Android Open Source Project (Google)",
                license = "Apache 2.0",
                description = "Jetpack Compose UI runtime, Material 3, and local SQLite Room database.",
                sourceUrl = "https://developer.android.com/jetpack",
                licenseAsset = "licenses/Haze-LICENSE.txt"
            ),
            LicenseEntry(
                name = "Kotlin Standard Library",
                flair = "Language",
                author = "JetBrains s.r.o.",
                license = "Apache 2.0",
                description = "Core Kotlin runtime and coroutines.",
                sourceUrl = "https://github.com/JetBrains/kotlin",
                licenseAsset = "licenses/Haze-LICENSE.txt"
            ),
            LicenseEntry(
                name = "Haze Blur Library",
                flair = "UI Blur",
                author = "Chris Banes",
                license = "Apache 2.0",
                description = "Frosted glass acrylic blur effects.",
                sourceUrl = "https://github.com/chrisbanes/haze",
                licenseAsset = "licenses/Haze-LICENSE.txt"
            ),
            LicenseEntry(
                name = "Vico Charts",
                flair = "Charts",
                author = "Patryk Goworowski & Patrick Michalik",
                license = "Apache 2.0",
                description = "Compose charting library for health and fitness graphs.",
                sourceUrl = "https://github.com/patrykandpatrick/vico",
                licenseAsset = "licenses/Haze-LICENSE.txt"
            ),
            LicenseEntry(
                name = "osmdroid",
                flair = "Maps",
                author = "osmdroid contributors",
                license = "Apache 2.0",
                description = "OpenStreetMap map view for GPS workout routes.",
                sourceUrl = "https://github.com/osmdroid/osmdroid",
                licenseAsset = "licenses/Haze-LICENSE.txt"
            ),
            LicenseEntry(
                name = "ZXing Android Embedded",
                flair = "Barcode Scanner",
                author = "Journey Mobile & ZXing contributors",
                license = "Apache 2.0",
                description = "Camera barcode scanner for Starbucks & Loyalty Cards tiles.",
                sourceUrl = "https://github.com/journeyapps/zxing-android-embedded",
                licenseAsset = "licenses/Haze-LICENSE.txt"
            ),
            LicenseEntry(
                name = "AndroidX Health Connect Client",
                flair = "Health Sync",
                author = "The Android Open Source Project",
                license = "Apache 2.0",
                description = "On-device sync for steps, heart rate, sleep, workouts, and weight.",
                sourceUrl = "https://developer.android.com/jetpack/androidx/releases/health-connect",
                licenseAsset = "licenses/Haze-LICENSE.txt"
            )
        )
    }

    val dataEntries = remember {
        listOf(
            LicenseEntry(
                name = "OpenStreetMap",
                flair = "Map & Golf Data",
                author = "OpenStreetMap contributors",
                license = "ODbL 1.0",
                description = "Map tiles for GPS routes plus Nominatim search and OSM API v0.6 / Overpass golf course hole & green GPS.",
                sourceUrl = "https://www.openstreetmap.org/copyright",
                customLicenseText = "Map & golf course geometry data © OpenStreetMap contributors.\n\n" +
                    "OpenStreetMap data (including Nominatim search, API v0.6, and Overpass queries) is available under the Open Database License (ODbL) v1.0, and map tile cartography is licensed under CC BY-SA 2.0.\n\n" +
                    "You are free to copy, distribute, transmit, and adapt OpenStreetMap data as long as you credit OpenStreetMap and its contributors. " +
                    "Full legal text: https://opendatacommons.org/licenses/odbl/1-0/"
            ),
            LicenseEntry(
                name = "OpenGolfAPI",
                flair = "Golf Scorecards",
                author = "OpenGolfAPI contributors",
                license = "ODbL 1.0",
                description = "Open golf course scorecard metadata (par, stroke index, yardages) used to enrich imported courses.",
                sourceUrl = "https://opengolfapi.org",
                customLicenseText = "Golf scorecard metadata © OpenGolfAPI contributors.\n\n" +
                    "OpenGolfAPI course data is licensed under the Open Database License (ODbL) v1.0.\n\n" +
                    "Full legal text: https://opendatacommons.org/licenses/odbl/1-0/"
            ),
            LicenseEntry(
                name = "Open-Meteo",
                flair = "Weather Data",
                author = "Open-Meteo.com",
                license = "CC BY 4.0",
                description = "Weather forecasts powering the Weather Live Tile.",
                sourceUrl = "https://open-meteo.com/en/terms",
                customLicenseText = "Weather data by Open-Meteo.com.\n\n" +
                    "Licensed under the Creative Commons Attribution 4.0 International License (CC BY 4.0) for non-commercial use.\n\n" +
                    "You are free to share and adapt the material for any non-commercial purpose with appropriate credit, a link to the license, and indication of any changes.\n\n" +
                    "Full legal text: https://creativecommons.org/licenses/by/4.0/"
            ),
            LicenseEntry(
                name = "UCSD SOPAC / Garner Archive",
                flair = "GPS Ephemeris",
                author = "Scripps Orbit and Permanent Array Center (UC San Diego)",
                license = "Public Data",
                description = "Daily broadcast GPS RINEX navigation ephemeris source for custom firmware.",
                sourceUrl = "https://garner.ucsd.edu/pub/rinex/",
                customLicenseText = "Broadcast GPS RINEX navigation files are provided publicly by the Scripps Orbit and Permanent Array Center (SOPAC) Garner GNSS Archive at UC San Diego.\n\n" +
                    "Used on-demand by ReBand to fetch fresh GPS broadcast orbits for custom Band 2 firmware (>= 2.0.5202.10)."
            )
        )
    }

    val mediaEntries = remember {
        listOf(
            LicenseEntry(
                name = "Microsoft Fluent System Icons",
                flair = "Icons",
                author = "Microsoft Corporation",
                license = "MIT",
                description = "24px regular and filled Fluent vector icons.",
                sourceUrl = "https://github.com/microsoft/fluentui-system-icons",
                licenseAsset = "licenses/Fluent-System-Icons-LICENSE.txt"
            ),
            LicenseEntry(
                name = "Microsoft Selawik Typography",
                flair = "Font",
                author = "Microsoft Corporation",
                license = "SIL OFL 1.1",
                description = "Open-source geometric UI typography bundled in assets/fonts/.",
                sourceUrl = "https://github.com/microsoft/Selawik",
                licenseAsset = "licenses/Selawik-LICENSE.txt"
            ),
            LicenseEntry(
                name = "Pexels Preset Wallpapers",
                flair = "Wallpapers",
                author = "Mahmoud Ramadan, Mack Kamp, Oleg Gamulinskii & Fatih Turan",
                license = "Pexels",
                description = "Bundled sample lock-screen wallpapers in Appearance.",
                sourceUrl = "https://www.pexels.com/license/",
                licenseAsset = "licenses/Pexels-Wallpapers-ATTRIBUTION.txt"
            )
        )
    }

    val referenceEntries = remember {
        listOf(
            LicenseEntry(
                name = "ksiazkowicz / libmsftband",
                flair = "Protocol (MIT)",
                author = "ksiazkowicz & contributors",
                license = "MIT",
                description = "Sensor packet parsing and push/notification protocol definitions (BandSensors, BandNotification).",
                sourceUrl = "https://github.com/ksiazkowicz/libmsftband",
                customLicenseText = "MIT License\n\n" +
                    "Copyright (c) ksiazkowicz and libmsftband contributors.\n\n" +
                    "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the \"Software\"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:\n\n" +
                    "The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.\n\n" +
                    "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT."
            ),
            LicenseEntry(
                name = "hire-marat / msband-py",
                flair = "Protocol Ref",
                author = "hire-marat & contributors",
                license = "Reference",
                description = "Zippy framing, Bluetooth service UUIDs, and vibration pattern IDs (BandProtocol, ZippyProtocol, BandVibration).",
                sourceUrl = "https://github.com/hire-marat/msband-py",
                customLicenseText = "Referenced for Microsoft Band Zippy framing, push service UUIDs, and firmware vibration pattern IDs (upstream of MicrosoftBandDev/msband-lib-9th)."
            ),
            LicenseEntry(
                name = "Gadgetbridge (PR #2746)",
                flair = "UUID Reference",
                author = "Freeyourgadget / Gadgetbridge contributors (ITCactus)",
                license = "AGPL-3.0 (Ref)",
                description = "Hardware Bluetooth GATT / RFCOMM UUID constants (ITCactus/MsftBandConstants.java) referenced in BandUUIDs.",
                sourceUrl = "https://codeberg.org/Freeyourgadget/Gadgetbridge",
                customLicenseText = "Gadgetbridge PR #2746 (ITCactus/MsftBandConstants.java) was referenced solely for Microsoft Band hardware Bluetooth service and characteristic UUID constants. No Gadgetbridge source code is copied into ReBand."
            ),
            LicenseEntry(
                name = "MicrosoftBandDev / msband-lib-9th",
                flair = "Reference",
                author = "MicrosoftBandDev contributors",
                license = "Reference",
                description = "Initial Cargo Bluetooth protocol framing and command reference for Band 1 & Band 2.",
                sourceUrl = "https://github.com/MicrosoftBandDev/msband-lib-9th",
                customLicenseText = "Used as a protocol reference for Microsoft Band 1 & Band 2 Cargo Bluetooth communication. No source code from this repository is compiled into ReBand."
            ),
            LicenseEntry(
                name = "MicrosoftBandDev / archive",
                flair = "Reference",
                author = "MicrosoftBandDev contributors",
                license = "Reference",
                description = "Band 2 flash dump layout reference for custom firmware research.",
                sourceUrl = "https://github.com/MicrosoftBandDev/archive",
                customLicenseText = "Referenced for Microsoft Band 2 flash memory layout and community firmware documentation. No source code or binaries from this repository are shipped in ReBand."
            )
        )
    }

    selectedEntry?.let { entry ->
        val fullText = remember(entry) {
            entry.licenseAsset?.let { path ->
                runCatching { context.assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()
            } ?: entry.customLicenseText ?: entry.description
        }
        AlertDialog(
            onDismissRequest = { selectedEntry = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "© ${entry.author} · ${entry.license}",
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyPrimaryLight
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = fullText,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = EnvoyTextSecondary,
                        lineHeight = 16.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedEntry = null }) {
                    Text("Close", color = EnvoyPrimaryLight)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.sourceUrl)))
                    }
                }) {
                    Text("View Source", color = EnvoyTextSecondary)
                }
            },
            containerColor = EnvoySurface
        )
    }

    androidx.activity.compose.BackHandler(onBack = onBack)
    @OptIn(ExperimentalMaterial3Api::class)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Licenses & Attributions",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = FluentIcons.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = EnvoyBackground)
            )
        },
        containerColor = EnvoyBackground
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FluentAcrylicContainer(Modifier.fillMaxWidth()) {
                Text(
                    text = "ReBand is built with open-source libraries, public data feeds, and community research. " +
                        "Tap any item below to view its full license text and source link.",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }

            Text(
                "Libraries & Frameworks",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = EnvoyPrimaryLight
            )
            libraryEntries.forEach { entry ->
                LicenseRow(entry = entry, onClick = { selectedEntry = entry })
            }

            Spacer(Modifier.height(4.dp))
            Text(
                "Live Data Sources",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = EnvoyPrimaryLight
            )
            dataEntries.forEach { entry ->
                LicenseRow(entry = entry, onClick = { selectedEntry = entry })
            }

            Spacer(Modifier.height(4.dp))
            Text(
                "Icons, Fonts & Media",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = EnvoyPrimaryLight
            )
            mediaEntries.forEach { entry ->
                LicenseRow(entry = entry, onClick = { selectedEntry = entry })
            }

            Spacer(Modifier.height(4.dp))
            Text(
                "Band Protocol & Firmware References",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = EnvoyPrimaryLight
            )
            referenceEntries.forEach { entry ->
                LicenseRow(entry = entry, onClick = { selectedEntry = entry })
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun LicenseRow(
    entry: LicenseEntry,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FluentAcrylicCard)
            .border(BorderStroke(1.dp, FluentStrokeSubtle), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .background(EnvoyPrimary.copy(alpha = 0.20f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = entry.flair,
                    style = MaterialTheme.typography.labelSmall,
                    color = EnvoyPrimaryLight,
                    maxLines = 1
                )
            }
            Box(
                modifier = Modifier
                    .background(EnvoyConnected.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = entry.license,
                    style = MaterialTheme.typography.labelSmall,
                    color = EnvoyConnected,
                    maxLines = 1
                )
            }
            Icon(
                imageVector = FluentIcons.ChevronRight,
                contentDescription = "View license",
                tint = EnvoyTextMuted,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = "© ${entry.author}",
            style = MaterialTheme.typography.labelSmall,
            color = EnvoyTextSecondary
        )
        Text(
            text = entry.description,
            style = MaterialTheme.typography.bodySmall,
            fontSize = 11.sp,
            color = EnvoyTextMuted
        )
    }
}

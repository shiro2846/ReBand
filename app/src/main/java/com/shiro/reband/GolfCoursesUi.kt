@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shiro.reband.ui.theme.*
import java.util.Locale
import java.util.UUID

@Composable
fun GolfCoursesView(
    viewModel: BandViewModel,
    showInlineCustomButton: Boolean = true
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val courses by viewModel.golfCourses.collectAsState()
    val syncedCourseId by viewModel.syncedGolfCourseId.collectAsState()
    val searchResults by viewModel.golfSearchResults.collectAsState()
    val isSearching by viewModel.isSearchingGolf.collectAsState()
    val isSyncing by viewModel.isSyncingGolf.collectAsState()
    val statusMsg by viewModel.golfStatus.collectAsState()

    var selectedTab by remember { mutableStateOf(0) } // 0 = My Courses, 1 = Search OSM
    var searchQuery by remember { mutableStateOf("") }
    var editingCourse by remember { mutableStateOf<GolfCourse?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                label = { Text("My Courses (${courses.size})") }
            )
            FilterChip(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                label = { Text("Search OSM") }
            )
            Spacer(modifier = Modifier.weight(1f))
            if (showInlineCustomButton) {
                TextButton(
                    onClick = {
                        editingCourse = GolfCourse(
                            id = UUID.randomUUID().toString(),
                            name = "New Golf Course",
                            city = "",
                            teeName = "Regular",
                            source = "Custom",
                            holes = (1..9).map { n ->
                                GolfHole(number = n, name = "Hole $n", par = 4, handicap = n, lengthYards = 380)
                            }
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Custom", fontSize = 13.sp)
                }
            }
        }

        if (isSearching || isSyncing) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = EnvoyPrimary
            )
        }

        if (!statusMsg.isNullOrBlank()) {
            FluentCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = EnvoyPrimaryLight,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        statusMsg!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextPrimary
                    )
                }
            }
        }

        if (selectedTab == 0) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (courses.isEmpty()) {
                    item {
                        FluentCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Default.GolfCourse,
                                    contentDescription = null,
                                    tint = EnvoyTextSecondary,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    "No courses saved yet",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = EnvoyTextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "Switch to \"Search OSM\" to import a real course with GPS or tap \"+ Custom\".",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                        }
                    }
                } else {
                    items(courses, key = { it.id }) { course ->
                        val isSynced = syncedCourseId == course.id
                        FluentCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            course.name,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = EnvoyTextPrimary
                                        )
                                        val meta = listOfNotNull(
                                            course.city.takeIf { it.isNotBlank() },
                                            "${course.holes.size} holes",
                                            "Par ${course.totalPar}",
                                            "${course.totalYards} yds"
                                        ).joinToString(" · ")
                                        Text(
                                            meta,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EnvoyTextSecondary
                                        )
                                        Text(
                                            if (course.hasPlaceholderGreens) "Missing hole GPS · reimport before syncing" else "${course.mappedGpsHoles}/${course.holes.size} holes with GPS · ${course.source}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (course.mappedGpsHoles > 0) EnvoyConnected else EnvoyTextSecondary
                                        )
                                    }
                                    if (isSynced) {
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = "Synced to Band",
                                            tint = EnvoyConnected,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = { viewModel.syncGolfCourseToBand(course) },
                                        enabled = isConnected && !isSyncing && !course.hasPlaceholderGreens,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            Icons.Default.Watch,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(if (isSynced) "Re-Sync to Band" else "Sync to Band", fontSize = 13.sp)
                                    }
                                    OutlinedButton(
                                        onClick = { editingCourse = course },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Edit,
                                            contentDescription = "Edit",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    IconButton(onClick = { viewModel.deleteGolfCourse(course.id) }) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "Delete",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Search global golf courses via OpenStreetMap (free, no API key). Hole & green front/center/back GPS are downloaded automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Course name or city") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { viewModel.searchGolfCourses(searchQuery) },
                        enabled = !isSearching && searchQuery.trim().length >= 2
                    ) {
                        Icon(Icons.Default.Search, contentDescription = "Search")
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(searchResults, key = { it.id }) { res ->
                        FluentCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        res.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = EnvoyTextPrimary
                                    )
                                    if (res.city.isNotBlank()) {
                                        Text(
                                            res.city,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EnvoyTextSecondary
                                        )
                                    }
                                    Text(
                                        String.format(Locale.US, "%.4f, %.4f", res.lat, res.lon),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EnvoyTextSecondary
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        viewModel.importGolfCourseFromOsm(res)
                                        selectedTab = 0
                                    },
                                    enabled = !isSearching
                                ) {
                                    Text("Import", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingCourse?.let { draft ->
        GolfCourseEditorDialog(
            initial = draft,
            onDismiss = { editingCourse = null },
            onSave = { saved ->
                viewModel.saveGolfCourse(saved)
                editingCourse = null
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GolfCoursesDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = EnvoyBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            "Golf Courses",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = EnvoyTextPrimary
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = EnvoySurface,
                        titleContentColor = EnvoyTextPrimary
                    )
                )
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                GolfCoursesView(viewModel = viewModel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GolfCourseEditorDialog(
    initial: GolfCourse,
    onDismiss: () -> Unit,
    onSave: (GolfCourse) -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial.name) }
    var city by remember(initial) { mutableStateOf(initial.city) }
    var teeName by remember(initial) { mutableStateOf(initial.teeName) }
    var holes by remember(initial) { mutableStateOf(initial.holes) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = EnvoyBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            "Edit Golf Course",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = EnvoyTextPrimary)
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                onSave(
                                    initial.copy(
                                        name = name.trim().ifBlank { "Golf Course" },
                                        city = city.trim(),
                                        teeName = teeName.trim().ifBlank { "Regular" },
                                        holes = holes
                                    )
                                )
                            }
                        ) {
                            Text("Save", fontWeight = FontWeight.Bold)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = EnvoySurface,
                        titleContentColor = EnvoyTextPrimary
                    )
                )
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(60) },
                        label = { Text("Course Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = city,
                            onValueChange = { city = it.take(40) },
                            label = { Text("City / Location") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = teeName,
                            onValueChange = { teeName = it.take(24) },
                            label = { Text("Tee Box") },
                            singleLine = true,
                            modifier = Modifier.weight(0.8f)
                        )
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Holes (${holes.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = EnvoyPrimaryLight,
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = holes.size == 9,
                            onClick = {
                                holes = (1..9).map { n ->
                                    holes.getOrNull(n - 1) ?: GolfHole(number = n, par = 4, handicap = n, lengthYards = 380)
                                }
                            },
                            label = { Text("9 Holes") }
                        )
                        FilterChip(
                            selected = holes.size == 18,
                            onClick = {
                                holes = (1..18).map { n ->
                                    holes.getOrNull(n - 1) ?: GolfHole(number = n, par = 4, handicap = n, lengthYards = 380)
                                }
                            },
                            label = { Text("18 Holes") }
                        )
                    }
                }

                itemsIndexed(holes, key = { idx, _ -> idx }) { idx, hole ->
                    FluentCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Hole ${hole.number}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = EnvoyTextPrimary
                                )
                                Text(
                                    if (hole.greenCenter.isValid) {
                                        String.format(Locale.US, "GPS %.4f, %.4f", hole.greenCenter.lat, hole.greenCenter.lon)
                                    } else {
                                        "No GPS pin yet"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (hole.greenCenter.isValid) EnvoyConnected else EnvoyTextSecondary
                                )
                            }
                            // Par selector (3, 4, 5)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf(3, 4, 5).forEach { p ->
                                    FilterChip(
                                        selected = hole.par == p,
                                        onClick = {
                                            holes = holes.mapIndexed { i, h ->
                                                if (i == idx) h.copy(par = p) else h
                                            }
                                        },
                                        label = { Text("P$p", fontSize = 11.sp) }
                                    )
                                }
                            }
                            // Yardage compact display
                            Text(
                                "${hole.effectiveLengthYards()}y",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = EnvoyTextSecondary
                            )
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }
}

@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shiro.reband.ui.theme.*
import java.util.UUID

@Composable
fun GuidedWorkoutsView(viewModel: BandViewModel) {
    val isConnected by viewModel.isConnected.collectAsState()
    val plans by viewModel.guidedWorkoutPlans.collectAsState()
    val syncedPlanId by viewModel.syncedGuidedWorkoutId.collectAsState()
    val isSyncing by viewModel.isSyncingGuidedWorkout.collectAsState()
    val syncStatus by viewModel.guidedWorkoutSyncStatus.collectAsState()

    var editingPlan by remember { mutableStateOf<GuidedWorkoutPlan?>(null) }
    var isNewPlan by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Guided Workouts",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = EnvoyTextPrimary
                    )
                    Text(
                        "Sync step-by-step routines to your Band's Guided Workout tile",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        isNewPlan = true
                        editingPlan = GuidedWorkoutPlan(
                            id = UUID.randomUUID().toString(),
                            name = "My Workout",
                            subtitle = "Custom routine",
                            circuits = listOf(
                                GuidedWorkoutCircuit(
                                    name = "Main Circuit",
                                    rounds = 2,
                                    exercises = listOf(
                                        GuidedWorkoutExercise(name = "Push-ups", completionType = GuidedCompletionType.REPS, completionValue = 12),
                                        GuidedWorkoutExercise(name = "Squats", completionType = GuidedCompletionType.REPS, completionValue = 15),
                                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 30, isRest = true)
                                    )
                                )
                            )
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Plan", fontSize = 12.sp)
                }
            }
        }

        if (!syncStatus.isNullOrBlank()) {
            item {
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
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                Icons.Default.Info,
                                contentDescription = null,
                                tint = EnvoyPrimaryLight,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            syncStatus!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (plans.isEmpty()) {
            item {
                FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("No Guided Workouts yet", style = MaterialTheme.typography.titleSmall, color = EnvoyTextPrimary)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Tap \"New Plan\" to create a timed or rep-based workout for your Band.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                    }
                }
            }
        } else {
            items(plans, key = { it.id }) { plan ->
                val isOnBand = plan.id == syncedPlanId
                val roundsSummary = plan.circuits.firstOrNull()?.rounds?.let { r ->
                    if (r > 1) "$r rounds" else "1 round"
                } ?: "1 round"
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    plan.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = EnvoyTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (plan.subtitle.isNotBlank()) {
                                    Text(
                                        plan.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = EnvoyTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (isOnBand) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = EnvoyPrimary.copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, EnvoyPrimary.copy(alpha = 0.5f))
                                ) {
                                    Text(
                                        "On Band",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EnvoyPrimaryLight,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "~${plan.estimatedMinutes} min · ${plan.totalSteps} steps · $roundsSummary",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextSecondary
                        )

                        val previewSteps = plan.circuits.firstOrNull()?.exercises
                            ?.filterNot { it.isRest }
                            ?.take(4)
                            ?.joinToString(" · ") { it.name }
                            .orEmpty()
                        if (previewSteps.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                previewSteps,
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    isNewPlan = false
                                    editingPlan = plan
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Edit", fontSize = 12.sp)
                            }
                            Button(
                                onClick = { viewModel.syncGuidedWorkoutToBand(plan) },
                                enabled = isConnected && !isSyncing,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    if (!isConnected) "Connect Band" else if (isOnBand) "Re-sync" else "Sync to Band",
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    editingPlan?.let { planToEdit ->
        GuidedWorkoutEditorDialog(
            initialPlan = planToEdit,
            isNew = isNewPlan,
            isConnected = isConnected,
            onDismiss = { editingPlan = null },
            onSave = { updated, syncAfter ->
                viewModel.saveGuidedWorkoutPlan(updated)
                if (syncAfter && isConnected) {
                    viewModel.syncGuidedWorkoutToBand(updated)
                }
                editingPlan = null
            },
            onDelete = {
                viewModel.deleteGuidedWorkoutPlan(planToEdit.id)
                editingPlan = null
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuidedWorkoutEditorDialog(
    initialPlan: GuidedWorkoutPlan,
    isNew: Boolean,
    isConnected: Boolean,
    onDismiss: () -> Unit,
    onSave: (GuidedWorkoutPlan, Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val initialCircuit = initialPlan.circuits.firstOrNull()
        ?: GuidedWorkoutCircuit(name = "Main Circuit", rounds = 1, exercises = emptyList())

    var planName by remember { mutableStateOf(initialPlan.name) }
    var subtitle by remember { mutableStateOf(initialPlan.subtitle) }
    var rounds by remember { mutableStateOf(initialCircuit.rounds.coerceIn(1, 10)) }
    var exercises by remember { mutableStateOf(initialCircuit.exercises) }

    fun buildPlan(): GuidedWorkoutPlan = initialPlan.copy(
        name = planName.trim().ifBlank { "Guided Workout" },
        subtitle = subtitle.trim(),
        circuits = listOf(
            initialCircuit.copy(
                name = planName.trim().ifBlank { "Main Circuit" },
                rounds = rounds,
                exercises = exercises
            )
        ),
        updatedAtMs = System.currentTimeMillis()
    )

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
                            if (isNew) "New Guided Workout" else "Edit Guided Workout",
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
                        if (!isNew) {
                            IconButton(onClick = onDelete) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete Plan", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = EnvoyBackground)
                )
            },
            bottomBar = {
                Surface(color = EnvoySurface, tonalElevation = 4.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onSave(buildPlan(), false) },
                            enabled = exercises.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Save")
                        }
                        Button(
                            onClick = { onSave(buildPlan(), true) },
                            enabled = exercises.isNotEmpty() && isConnected,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isConnected) "Save & Sync" else "Connect to Sync")
                        }
                    }
                }
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    OutlinedTextField(
                        value = planName,
                        onValueChange = { planName = it },
                        label = { Text("Workout Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    OutlinedTextField(
                        value = subtitle,
                        onValueChange = { subtitle = it },
                        label = { Text("Subtitle / Description") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Rounds", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                Text("Repeat this exercise list $rounds time${if (rounds == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { if (rounds > 1) rounds-- }) {
                                    Icon(Icons.Default.Remove, contentDescription = "Fewer rounds", tint = EnvoyTextPrimary)
                                }
                                Text(
                                    "$rounds",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = EnvoyPrimaryLight,
                                    modifier = Modifier.padding(horizontal = 8.dp)
                                )
                                IconButton(onClick = { if (rounds < 10) rounds++ }) {
                                    Icon(Icons.Default.Add, contentDescription = "More rounds", tint = EnvoyTextPrimary)
                                }
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Exercises & Rest (${exercises.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = EnvoyPrimaryLight
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = {
                                    exercises = exercises + GuidedWorkoutExercise(
                                        name = "Rest",
                                        completionType = GuidedCompletionType.SECONDS,
                                        completionValue = 30,
                                        isRest = true
                                    )
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("+ Rest", fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    exercises = exercises + GuidedWorkoutExercise(
                                        name = "New Exercise",
                                        completionType = GuidedCompletionType.SECONDS,
                                        completionValue = 30,
                                        isRest = false
                                    )
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("+ Exercise", fontSize = 12.sp)
                            }
                        }
                    }
                }

                itemsIndexed(exercises, key = { _, ex -> ex.id }) { idx, ex ->
                    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedTextField(
                                    value = ex.name,
                                    onValueChange = { newName ->
                                        exercises = exercises.toMutableList().also {
                                            it[idx] = ex.copy(name = newName)
                                        }
                                    },
                                    label = { Text(if (ex.isRest) "Rest Step" else "Exercise ${idx + 1}") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Column {
                                    IconButton(
                                        onClick = {
                                            if (idx > 0) {
                                                val list = exercises.toMutableList()
                                                val tmp = list[idx - 1]
                                                list[idx - 1] = list[idx]
                                                list[idx] = tmp
                                                exercises = list
                                            }
                                        },
                                        enabled = idx > 0,
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move up", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            if (idx < exercises.lastIndex) {
                                                val list = exercises.toMutableList()
                                                val tmp = list[idx + 1]
                                                list[idx + 1] = list[idx]
                                                list[idx] = tmp
                                                exercises = list
                                            }
                                        },
                                        enabled = idx < exercises.lastIndex,
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move down", modifier = Modifier.size(18.dp))
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        exercises = exercises.toMutableList().also { it.removeAt(idx) }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val types = listOf(
                                    GuidedCompletionType.SECONDS,
                                    GuidedCompletionType.REPS,
                                    GuidedCompletionType.MANUAL
                                )
                                types.forEach { t ->
                                    FilterChip(
                                        selected = ex.completionType == t,
                                        onClick = {
                                            val defaultVal = when (t) {
                                                GuidedCompletionType.SECONDS -> if (ex.completionValue <= 0) 30 else ex.completionValue
                                                GuidedCompletionType.REPS -> if (ex.completionValue <= 0) 12 else ex.completionValue
                                                else -> 0
                                            }
                                            exercises = exercises.toMutableList().also {
                                                it[idx] = ex.copy(completionType = t, completionValue = defaultVal)
                                            }
                                        },
                                        label = { Text(t.label, fontSize = 11.sp) }
                                    )
                                }
                                if (ex.completionType != GuidedCompletionType.MANUAL) {
                                    OutlinedTextField(
                                        value = if (ex.completionValue > 0) ex.completionValue.toString() else "",
                                        onValueChange = { raw ->
                                            val v = raw.filter { it.isDigit() }.take(4).toIntOrNull() ?: 0
                                            exercises = exercises.toMutableList().also {
                                                it[idx] = ex.copy(completionValue = v)
                                            }
                                        },
                                        suffix = { Text(ex.completionType.unitSuffix, fontSize = 11.sp) },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

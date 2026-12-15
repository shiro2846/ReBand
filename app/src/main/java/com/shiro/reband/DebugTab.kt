@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

@Composable
fun DebugTab(viewModel: BandViewModel) {
    var subTab by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab) {
            Tab(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                text = { Text("Sensors") },
                icon = { Icon(Icons.Default.Refresh, contentDescription = "Sensors") }
            )
            Tab(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                text = { Text("Commands") },
                icon = { Icon(Icons.Default.PlayArrow, contentDescription = "Commands") }
            )
            Tab(
                selected = subTab == 2,
                onClick = { subTab = 2 },
                text = { Text("Logs") },
                icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Logs") }
            )
        }

        when (subTab) {
            0 -> SensorsTab(viewModel)
            1 -> CommandsTab(viewModel)
            2 -> LogsTab(viewModel)
        }
    }
}

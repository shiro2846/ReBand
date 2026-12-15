package com.shiro.reband

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shiro.reband.ui.theme.*
import dev.chrisbanes.haze.*

// Separate the decorative backdrop from foreground content to avoid recursive blur.
val LocalCardBackdrop = staticCompositionLocalOf<HazeState?> { null }

@Composable
fun rememberFluentHaze(): HazeState = remember { HazeState() }

fun Modifier.fluentHazeBackdrop(state: HazeState?): Modifier =
    if (state != null) this.haze(state) else this

fun Modifier.fluentHazeContent(state: HazeState?, tint: Color = FluentAcrylicSurface): Modifier =
    if (state != null) this.haze(state, HazeStyle(tint = tint, blurRadius = 24.dp, noiseFactor = 0.025f)) else this

@Composable
fun Modifier.fluentGlass(
    shape: Shape = RoundedCornerShape(12.dp),
    state: HazeState? = LocalCardBackdrop.current,
    tint: Color = FluentAcrylicCard,
): Modifier = clip(shape)
    .background(tint)
    .border(BorderStroke(1.dp, FluentStrokeCard), shape)

@Composable
fun FluentBackdrop(modifier: Modifier = Modifier) {
    Box(modifier.background(EnvoyBackground))
}

// Shared card material keeps the five tabs visually consistent.
@Composable
fun FluentCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fluentGlass(shape).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier), content = content)
}

@Composable
fun FluentAcrylicContainer(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    content: @Composable () -> Unit
) {
    Box(modifier.fluentGlass(shape)) { content() }
}

/** Shared pivot tab with clean 4px-grid bottom indicator. */
@Composable
fun FluentPivotTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) EnvoyTextPrimary else EnvoyTextSecondary
        )
        Box(
            modifier = Modifier
                .width(24.dp)
                .height(2.dp)
                .background(
                    color = if (selected) EnvoyPrimaryLight else Color.Transparent,
                    shape = RoundedCornerShape(1.dp)
                )
        )
    }
}

/** Quiet status badge: raised neutral surface with hairline and semantic dot/text. */
@Composable
fun FluentStatusBadge(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = EnvoySurfaceVariant,
        border = BorderStroke(1.dp, FluentStrokeCard)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(accent, CircleShape)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextSecondary
            )
        }
    }
}

/** Consistent top-right Sync action button shared across Summary, Sleep, and Fitness. */
@Composable
fun FluentSyncAction(
    isSyncing: Boolean,
    enabled: Boolean,
    label: String = "Sync",
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled && !isSyncing,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    ) {
        if (isSyncing) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.5.dp,
                color = EnvoyPrimaryLight
            )
        } else {
            Icon(
                FluentIcons.Refresh,
                contentDescription = label,
                tint = if (enabled) EnvoyPrimaryLight else EnvoyTextMuted,
                modifier = Modifier.size(16.dp)
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(
            text = if (isSyncing) "Syncing" else label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled || isSyncing) EnvoyPrimaryLight else EnvoyTextMuted
        )
    }
}

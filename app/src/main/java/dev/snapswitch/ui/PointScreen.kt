package dev.snapswitch.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.snapswitch.ha.ConnectionState
import kotlinx.coroutines.delay

/**
 * The pointing screen. Raise the arm with the watch toward a taught device: the status dot at
 * the top warms as the aim nears one, and when it locks the screen's edge glows and the name
 * shows. Snap to switch it; turn the crown to dim it.
 */
@Composable
fun PointScreen(vm: SnapViewModel, onMenu: () -> Unit, onTeach: () -> Unit) {
    val aim by vm.aim.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val entities by vm.ha.entities.collectAsStateWithLifecycle()
    val connection by vm.ha.connection.collectAsStateWithLifecycle()
    val paused by vm.settings.paused.collectAsStateWithLifecycle()
    val feedback by vm.feedback.collectAsStateWithLifecycle()
    val compassBad by vm.sensing.compassUnreliable.collectAsStateWithLifecycle()
    val lastActive by vm.lastActiveMs.collectAsStateWithLifecycle()
    val keepAwakeSec by vm.settings.keepAwakeSec.collectAsStateWithLifecycle()

    // Keep the screen on for a while after the arm last locked onto something.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = SystemClock.elapsedRealtime() } }
    if (keepAwakeSec > 0 && now - lastActive < keepAwakeSec * 1000L) KeepScreenOn()

    val locked = aim.locked
    val lockedState = locked?.let { entities[it.entityId] }
    val accent = MaterialTheme.colorScheme.primary
    val glow by animateFloatAsState(if (locked != null && !paused) 1f else 0f, tween(220), label = "glow")
    val dotColor by animateColorAsState(
        when {
            paused -> Color(0xFF555555)
            aim.confirming != null -> Color(0xFFFFB74D)
            locked != null -> accent
            aim.near != null -> Color(0xFFB08A5A)
            else -> Color(0xFF3A3A3A)
        },
        label = "dot",
    )

    // Crown: turn the locked device's dial. The overlay shows while it's turning.
    val focus = remember { FocusRequester() }
    var dialShownAt by remember { mutableLongStateOf(0L) }
    var dialLevel by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val dial = vm.dialOf(lockedState)
    // `now` ticks each second and on every crown turn, so the overlay fades within a second or two.
    val dialVisible = dial != null && now - dialShownAt < 1_500

    Box(
        Modifier
            .fillMaxSize()
            .onRotaryScrollEvent { e ->
                vm.turnCrown(e.verticalScrollPixels / 1200f)?.let {
                    dialLevel = it
                    dialShownAt = SystemClock.elapsedRealtime()
                    now = dialShownAt
                }
                true
            }
            .focusRequester(focus)
            .focusable(),
    ) {
        // The edge glow: the whole rim lights in the accent colour when a snap will act.
        Canvas(Modifier.fillMaxSize()) {
            if (glow > 0f) {
                val r = size.minDimension / 2
                drawCircle(
                    Brush.radialGradient(
                        0.70f to Color.Transparent,
                        1f to accent.copy(alpha = 0.55f * glow),
                        center = center, radius = r,
                    ),
                    radius = r,
                )
            }
            if (dial != null && dialVisible) {
                val stroke = 6.dp.toPx()
                val inset = stroke / 2 + 2.dp.toPx()
                drawArc(
                    Color.White.copy(alpha = 0.15f), startAngle = 135f, sweepAngle = 270f, useCenter = false,
                    topLeft = Offset(inset, inset), size = androidx.compose.ui.geometry.Size(size.width - 2 * inset, size.height - 2 * inset),
                    style = Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
                drawArc(
                    accent, startAngle = 135f, sweepAngle = 270f * dialLevel, useCenter = false,
                    topLeft = Offset(inset, inset), size = androidx.compose.ui.geometry.Size(size.width - 2 * inset, size.height - 2 * inset),
                    style = Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
        }

        // The status dot. Tap it to pause or resume snapping.
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp)
                .size(36.dp)
                .clickable(onClickLabel = if (paused) "Resume snaps" else "Pause snaps") { vm.settings.setPaused(!paused) },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(14.dp)) {
                if (paused) drawCircle(dotColor, style = Stroke(2.dp.toPx()))
                else drawCircle(dotColor)
            }
        }

        Column(
            Modifier.fillMaxSize().padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                targets.isEmpty() -> {
                    Text("Teach the watch where your devices are", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = onTeach, label = { Text("Teach a device") })
                }
                paused -> {
                    Text("Paused", style = MaterialTheme.typography.titleMedium)
                    Text("Tap the dot to resume", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                locked != null -> {
                    Text(
                        locked.name, style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val area = vm.ha.registry.value.areaName(locked.entityId)
                    val status = when {
                        aim.confirming?.entityId == locked.entityId -> "Snap again to confirm"
                        dial != null && dialVisible -> "${dial.first.label} ${(dialLevel * 100).toInt()}%"
                        lockedState == null -> null
                        else -> stateLabel(lockedState)
                    }
                    listOfNotNull(area, status).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                    aim.alternative?.let { alt ->
                        Spacer(Modifier.height(6.dp))
                        CompactButton(onClick = vm::pickAlternative, label = { Text("…or ${alt.name}?", maxLines = 1, overflow = TextOverflow.Ellipsis) })
                    }
                }
                aim.near != null -> Text(aim.near!!.name, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.45f), textAlign = TextAlign.Center)
                else -> {
                    Text("Point at a device", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (compassBad) Text(
                        "Compass needs calibrating: move the watch in a figure eight",
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Bottom: the last snap's outcome, or the connection's state, and the menu.
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val fb = feedback
            var showFeedback by remember { mutableStateOf(false) }
            LaunchedEffect(fb?.id) {
                showFeedback = fb != null
                if (fb != null) { delay(2_500); showFeedback = false; vm.clearFeedback(fb.id) }
            }
            val line = when {
                showFeedback && fb != null -> fb.text
                connection is ConnectionState.Connecting -> "Connecting…"
                connection is ConnectionState.Failed -> (connection as ConnectionState.Failed).message
                else -> null
            }
            AnimatedVisibility(line != null, enter = fadeIn(), exit = fadeOut()) {
                Text(
                    line.orEmpty(), style = MaterialTheme.typography.labelSmall, maxLines = 2, textAlign = TextAlign.Center,
                    color = if (fb?.ok == false && showFeedback || connection is ConnectionState.Failed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 40.dp).clickable(enabled = connection is ConnectionState.Failed) { vm.ha.retryNow() },
                )
            }
            IconButton(onClick = onMenu) { Icon(Icons.Rounded.Menu, contentDescription = "Menu") }
        }
    }
}

fun stateLabel(e: dev.snapswitch.ha.EntityState): String = when {
    e.isUnavailable -> "Unavailable"
    e.domain == "light" && e.state == "on" -> e.brightness?.let { "On · ${(it * 100).toInt()}%" } ?: "On"
    e.domain in setOf("scene", "script", "button", "input_button", "automation") -> "Snap to run"
    else -> e.state.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/** Keeps the screen on while in composition. */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

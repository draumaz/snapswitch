package dev.snapswitch.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import dev.snapswitch.ha.Actions
import dev.snapswitch.ha.EntityState

@Composable
fun MenuScreen(vm: SnapViewModel, onTeach: () -> Unit, onDevices: () -> Unit, onSettings: () -> Unit) {
    val targets by vm.targets.collectAsStateWithLifecycle()
    val paused by vm.settings.paused.collectAsStateWithLifecycle()
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("Snapswitch") } }
            item {
                Button(
                    onClick = onTeach, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.Add, null) }, label = { Text("Teach a device") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onDevices, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.Devices, null) }, label = { Text("Taught devices") },
                    secondaryLabel = { Text("${targets.size}") },
                )
            }
            item {
                SwitchButton(
                    checked = !paused, onCheckedChange = { vm.settings.setPaused(!it) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Snaps") }, secondaryLabel = { Text(if (paused) "Paused" else "On") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onSettings, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.Settings, null) }, label = { Text("Settings") },
                )
            }
        }
    }
}

/**
 * Everything a snap can act on, by room. A `snapswitch` label in Home Assistant (on entities,
 * devices or areas) narrows the list to what carries it.
 */
@Composable
fun TeachListScreen(vm: SnapViewModel, onPick: (EntityState) -> Unit) {
    val entities by vm.ha.entities.collectAsStateWithLifecycle()
    val registry by vm.ha.registry.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val taught = targets.map { it.entityId }.toSet()
    val groups = remember(entities, registry) {
        entities.values
            .filter { Actions.isSupported(it.entityId) && it.entityId !in registry.hidden }
            .filter { registry.labelled.isEmpty() || it.entityId in registry.labelled }
            .groupBy { registry.areaName(it.entityId) ?: "Unassigned" }
            .toSortedMap(compareBy<String> { it == "Unassigned" }.thenBy { it.lowercase() })
            .mapValues { (_, list) -> list.sortedBy { it.name.lowercase() } }
    }
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("Teach a device") } }
            if (groups.isEmpty()) item {
                Text(
                    if (entities.isEmpty()) "Waiting for Home Assistant…" else "Nothing here can be switched by a snap",
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                )
            }
            groups.forEach { (area, list) ->
                item(key = "area:$area") { ListHeader { Text(area, style = MaterialTheme.typography.labelMedium) } }
                list.forEach { e ->
                    item(key = e.entityId) {
                        FilledTonalButton(
                            onClick = { onPick(e) }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(e.name, maxLines = 2) },
                            secondaryLabel = if (e.entityId in taught) ({ Text("Taught · add a spot") }) else null,
                        )
                    }
                }
            }
        }
    }
}

/** The sweep: point at the device and move the arm gently around it while the ring fills. */
@Composable
fun TeachSweepScreen(vm: SnapViewModel, onDone: () -> Unit) {
    val teach by vm.teach.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val s = teach
        if (s is TeachState.Sweeping) {
            CircularProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxSize().padding(4.dp))
        }
        Column(
            Modifier.padding(horizontal = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when (s) {
                is TeachState.Sweeping -> {
                    Text(s.target.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (s.progress == 0f) "Raise your arm and point at it"
                        else "Keep pointing at it: sweep around it and take a few steps around the room",
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    )
                    if (s.refining) Text(
                        "Adding to what it learned before", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is TeachState.TooStill -> {
                    Text("Too still", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Sweep your arm a little around ${s.target.name} while the ring fills",
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = vm::retryTeach, label = { Text("Try again") })
                }
                is TeachState.Done -> {
                    Text("Got it", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Point at ${s.target.name} and snap. Teach it again from other spots you use it from.",
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = onDone, label = { Text("Done") })
                }
                TeachState.Idle -> Text("…")
            }
        }
    }
}

/** Taught devices. Hold one to refine its position with another sweep; tap to forget it. */
@Composable
fun DevicesScreen(vm: SnapViewModel, onRefine: (dev.snapswitch.aim.Target) -> Unit) {
    val targets by vm.targets.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf<String?>(null) }
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("Taught devices") } }
            if (targets.isEmpty()) item {
                Text("None yet", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
            }
            targets.sortedBy { it.name.lowercase() }.forEach { t ->
                item(key = t.entityId) {
                    val sure = confirming == t.entityId
                    FilledTonalButton(
                        onClick = { if (sure) { vm.forget(t.entityId); confirming = null } else confirming = t.entityId },
                        onLongClick = { confirming = null; onRefine(t) },
                        onLongClickLabel = "Refine position",
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (sure) ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                        else ButtonDefaults.filledTonalButtonColors(),
                        icon = if (sure) ({ Icon(Icons.Rounded.Delete, null) }) else null,
                        label = { Text(if (sure) "Forget ${t.name}?" else t.name, maxLines = 2) },
                        secondaryLabel = if (sure) null else ({ Text("Hold to refine") }),
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(vm: SnapViewModel) {
    val haptics by vm.settings.haptics.collectAsStateWithLifecycle()
    val awake by vm.settings.keepAwakeSec.collectAsStateWithLifecycle()
    val creds by vm.ha.credentials.collectAsStateWithLifecycle()
    var signOutSure by remember { mutableStateOf(false) }
    var forgetSure by remember { mutableStateOf(false) }
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("Settings") } }
            item {
                SwitchButton(
                    checked = haptics, onCheckedChange = vm.settings::setHaptics, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Wrist taps") },
                )
            }
            item {
                val options = listOf(0, 15, 30, 60)
                FilledTonalButton(
                    onClick = { vm.settings.setKeepAwakeSec(options[(options.indexOf(awake) + 1).mod(options.size)]) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Keep screen on") },
                    secondaryLabel = { Text(if (awake == 0) "Watch default" else "$awake s after pointing") },
                )
            }
            item { ListHeader { Text("Home Assistant", style = MaterialTheme.typography.labelMedium) } }
            item {
                Text(
                    creds?.baseUrl.orEmpty(), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                )
            }
            item {
                FilledTonalButton(
                    onClick = { if (forgetSure) { vm.forgetAll(); forgetSure = false } else forgetSure = true },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (forgetSure) "Tap again to forget all" else "Forget all devices") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = { if (signOutSure) vm.ha.signOut() else signOutSure = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    label = { Text(if (signOutSure) "Tap again to sign out" else "Sign out") },
                )
            }
        }
    }
}

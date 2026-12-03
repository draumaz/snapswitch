package dev.snapswitch.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SwipeToDismissBox
import dev.snapswitch.ha.EntityState

/** The app's screens. Everything but Point is reached from the menu and swiped away to go back. */
enum class Screen { Point, Menu, TeachList, TeachSweep, Devices, Settings }

@Composable
fun SnapRoot(vm: SnapViewModel) {
    val credentials by vm.ha.credentials.collectAsStateWithLifecycle()
    MaterialTheme(colorScheme = SnapColors) {
        AppScaffold {
            if (credentials == null) {
                SignInScreen(vm)
                return@AppScaffold
            }
            // Signed in earlier but local network access was since revoked: ask again.
            rememberLocalNetworkAccess()
            var stack by rememberSaveable { mutableStateOf(listOf(Screen.Point.name)) }
            val screen = Screen.valueOf(stack.last())
            fun push(s: Screen) { stack = stack + s.name }
            fun pop() {
                if (Screen.valueOf(stack.last()) == Screen.TeachSweep) vm.cancelTeach()
                stack = stack.dropLast(1)
            }

            val content: @Composable (Screen) -> Unit = { s ->
                when (s) {
                    Screen.Point -> PointScreen(
                        vm,
                        onMenu = { push(Screen.Menu) },
                        onTeach = { push(Screen.TeachList) },
                    )
                    Screen.Menu -> MenuScreen(
                        vm,
                        onTeach = { push(Screen.TeachList) },
                        onDevices = { push(Screen.Devices) },
                        onSettings = { push(Screen.Settings) },
                    )
                    Screen.TeachList -> TeachListScreen(vm) { e: EntityState ->
                        vm.teach(e.entityId, e.name)
                        push(Screen.TeachSweep)
                    }
                    Screen.TeachSweep -> TeachSweepScreen(
                        vm,
                        onDone = { vm.cancelTeach(); stack = listOf(Screen.Point.name) },
                    )
                    Screen.Devices -> DevicesScreen(vm) { t ->
                        vm.teach(t.entityId, t.name)
                        push(Screen.TeachSweep)
                    }
                    Screen.Settings -> SettingsScreen(vm)
                }
            }

            if (stack.size == 1) {
                content(screen)
            } else {
                // Swipe right to go back, with the screen underneath showing through.
                SwipeToDismissBox(onDismissed = { pop() }) { isBackground ->
                    if (isBackground) content(Screen.valueOf(stack[stack.size - 2])) else content(screen)
                }
            }
        }
    }
}

package dev.snapswitch

import android.app.Application
import dev.snapswitch.data.Settings
import dev.snapswitch.data.TargetStore
import dev.snapswitch.ha.HaClient
import kotlinx.coroutines.MainScope

/** The app's singletons; no DI framework. */
class SnapApp : Application() {
    val scope = MainScope()
    val ha by lazy { HaClient(this, scope) }
    val targets by lazy { TargetStore(this) }
    val settings by lazy { Settings(this) }
}

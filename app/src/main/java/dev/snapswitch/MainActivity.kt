package dev.snapswitch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.snapswitch.ui.SnapRoot
import dev.snapswitch.ui.SnapViewModel

class MainActivity : ComponentActivity() {
    private val vm: SnapViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Sensors and the Home Assistant session run only while the app is on screen.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = vm.onScreen(true)
            override fun onStop(owner: LifecycleOwner) = vm.onScreen(false)
        })
        setContent { SnapRoot(vm) }
    }
}

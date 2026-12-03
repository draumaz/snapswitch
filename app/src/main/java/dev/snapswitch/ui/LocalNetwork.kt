package dev.snapswitch.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * From Android 17, apps need ACCESS_LOCAL_NETWORK to reach anything on the home network, which
 * is where Home Assistant usually is (a public or Nabu Casa address works without it). Asks once
 * when first shown; the returned state is whether access is granted.
 */
@Composable
fun rememberLocalNetworkAccess(): Boolean {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasLocalNetwork(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) {
        if (!granted) launcher.launch(PERMISSION)
    }
    return granted
}

fun hasLocalNetwork(context: Context): Boolean =
    Build.VERSION.SDK_INT < 37 ||
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

private const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

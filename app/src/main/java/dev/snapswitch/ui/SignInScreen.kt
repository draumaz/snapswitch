package dev.snapswitch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.snapswitch.ha.HaAuth
import dev.snapswitch.ha.discoverServers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Sign in to Home Assistant: pick a server found on the network (or type its address), then
 * the username and password, and a one-time code if the account has two-factor sign-in.
 * Use an administrator account: only admins can read the rooms and labels.
 */
@Composable
fun SignInScreen(vm: SnapViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Ask for local network access first; only then look for servers (without it, Android
    // shows its own one-device picker over the app instead).
    val localNetwork = rememberLocalNetworkAccess()
    var servers by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(localNetwork) { if (localNetwork) discoverServers(context).collect { servers = it } }

    var url by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var step by remember { mutableStateOf<HaAuth.Step?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                error = e.message ?: "Couldn't sign in"
            } finally { busy = false }
        }
    }

    fun submit(values: Map<String, String>) = run {
        val s = step ?: vm.ha.withAuth { it.begin(url) }.also { step = it }
        when (val r = vm.ha.withAuth { it.submit(url, s, values) }) {
            is HaAuth.Result.SignedIn -> vm.ha.signedIn(url, r.tokens)
            is HaAuth.Result.NeedsInput -> { step = r.step; error = r.step.error; code = "" }
        }
    }

    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text(if (step?.isMfa == true) "Two-factor code" else "Home Assistant") } }
            if (step?.isMfa == true) {
                item { Field(code, { code = it }, "Code", KeyboardType.NumberPassword) }
                item {
                    Button(onClick = { submit(mapOf("code" to code)) }, enabled = !busy && code.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(), label = { Text(if (busy) "Checking…" else "Verify") })
                }
            } else {
                if (!localNetwork) item {
                    Text(
                        "Without local network access, only a public address will work",
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                }
                servers.forEach { s ->
                    item(key = s) {
                        FilledTonalButton(onClick = { url = s; step = null }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(s.removePrefix("http://").removePrefix("https://"), maxLines = 2) },
                            secondaryLabel = { Text(if (url == s) "Selected" else "Found on your network") })
                    }
                }
                item { Field(url, { url = it; step = null }, "http://homeassistant.local:8123", KeyboardType.Uri) }
                item { Field(username, { username = it }, "Username", KeyboardType.Text) }
                item { Field(password, { password = it }, "Password", KeyboardType.Password, secret = true) }
                item {
                    Button(
                        onClick = {
                            step = null
                            submit(mapOf("username" to username.trim(), "password" to password))
                        },
                        enabled = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (busy) "Signing in…" else "Sign in") },
                    )
                }
            }
            error?.let { msg ->
                item {
                    Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, type: KeyboardType, secret: Boolean = false) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

package dev.snapswitch.data

import android.content.Context
import androidx.core.content.edit
import dev.snapswitch.aim.Target
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The taught targets, in a JSON file in the app's private storage. Small (a few hundred
 * samples per device at most), so it's read once and rewritten whole on each change.
 */
class TargetStore(context: Context) {
    private val file = File(context.filesDir, "targets.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Target.serializer())

    private val _targets = MutableStateFlow(load())
    val targets: StateFlow<List<Target>> = _targets.asStateFlow()

    private fun load(): List<Target> =
        runCatching { json.decodeFromString(serializer, file.readText()).map { it.migrated() } }.getOrDefault(emptyList())

    @Synchronized
    fun update(transform: (List<Target>) -> List<Target>) {
        val next = transform(_targets.value)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(serializer, next))
        tmp.renameTo(file)
        _targets.value = next
    }

    fun clear() = update { emptyList() }
}

/** Small settings, in SharedPreferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _paused = MutableStateFlow(prefs.getBoolean(KEY_PAUSED, false))
    /** While paused, snaps do nothing (the cat jumped on your arm). */
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _haptics = MutableStateFlow(prefs.getBoolean(KEY_HAPTICS, true))
    val haptics: StateFlow<Boolean> = _haptics.asStateFlow()

    private val _keepAwakeSec = MutableStateFlow(prefs.getInt(KEY_AWAKE, 30))
    /** How long the screen stays on after the last thing you pointed at (0 = the watch's own timeout). */
    val keepAwakeSec: StateFlow<Int> = _keepAwakeSec.asStateFlow()

    fun setPaused(v: Boolean) { prefs.edit { putBoolean(KEY_PAUSED, v) }; _paused.value = v }
    fun setHaptics(v: Boolean) { prefs.edit { putBoolean(KEY_HAPTICS, v) }; _haptics.value = v }
    fun setKeepAwakeSec(v: Int) { prefs.edit { putInt(KEY_AWAKE, v) }; _keepAwakeSec.value = v }

    private companion object {
        const val KEY_PAUSED = "paused"
        const val KEY_HAPTICS = "haptics"
        const val KEY_AWAKE = "keep_awake_sec"
    }
}

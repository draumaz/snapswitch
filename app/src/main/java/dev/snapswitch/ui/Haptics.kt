package dev.snapswitch.ui

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.os.VibrationEffect.Composition as C

/**
 * The app's haptic vocabulary, so the feel stays consistent:
 * - [lock]: the aim settled on a device: one firm tap on the wrist, so you know a snap will
 *   land without looking at the watch;
 * - [power]: a snap switched something; on is a click and a rising swell, off a falling tap
 *   (Hearth's watch toggles);
 * - [arm]: two firm taps (Flick's wrist taps): snap again to confirm;
 * - [reject]: it didn't work.
 */
class Haptics(context: Context) {
    private val app = context.applicationContext
    private val vibrator: Vibrator? = app.getSystemService(VibratorManager::class.java)?.defaultVibrator
    private val settings by lazy { (app as dev.snapswitch.SnapApp).settings }

    private val primitives: Boolean = vibrator?.areAllPrimitivesSupported(
        C.PRIMITIVE_CLICK, C.PRIMITIVE_TICK, C.PRIMITIVE_QUICK_RISE, C.PRIMITIVE_QUICK_FALL,
    ) == true

    fun lock() = play { VibrationEffect.createOneShot(TAP_MS, 255) }

    fun power(on: Boolean) = play {
        when {
            !primitives -> VibrationEffect.createPredefined(if (on) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_CLICK)
            on -> VibrationEffect.startComposition()
                .addPrimitive(C.PRIMITIVE_CLICK, 0.85f)
                .addPrimitive(C.PRIMITIVE_QUICK_RISE, 0.75f, 20)
                .compose()
            else -> VibrationEffect.startComposition()
                .addPrimitive(C.PRIMITIVE_QUICK_FALL, 0.65f)
                .addPrimitive(C.PRIMITIVE_TICK, 0.45f, 15)
                .compose()
        }
    }

    fun arm() = play {
        VibrationEffect.createWaveform(longArrayOf(0, TAP_MS, 70, TAP_MS), intArrayOf(0, 255, 0, 255), -1)
    }

    fun reject() = play {
        VibrationEffect.createWaveform(longArrayOf(0, 60, 60, 60), intArrayOf(0, 120, 0, 120), -1)
    }

    private companion object {
        /** A firm tap rather than a buzz: short, at full strength (Flick's wrist taps). */
        const val TAP_MS = 30L
    }

    private inline fun play(effect: () -> VibrationEffect) {
        val v = vibrator ?: return
        if (!settings.haptics.value || !v.hasVibrator()) return
        runCatching { v.vibrate(effect()) }
    }
}

package dev.snapswitch.sense

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import dev.snapswitch.aim.Dir
import dev.snapswitch.gesture.SnapDetector
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

/** Where the forearm pointed at [tNs] (sensor clock, elapsedRealtimeNanos). */
data class Pointing(val tNs: Long, val dir: Dir, /** Wrist rotation speed, rad/s, smoothed. */ val turning: Float)

/**
 * The watch's motion sensors while the app is on screen: where the forearm points (from the
 * rotation vector, which fuses the compass with the gyro), and finger snaps (from the
 * accelerometer and gyro, through [SnapDetector]). Runs on its own thread; nothing is
 * registered between [start] and [stop].
 *
 * The forearm runs along the watch's x axis (9 to 3 o'clock). Which end is the hand depends on
 * the wrist, but matching only compares directions recorded the same way, so it doesn't matter.
 */
class Sensing(context: Context) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val rotation: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val available: Boolean get() = rotation != null && accel != null && gyro != null

    private var thread: HandlerThread? = null
    private val detector = SnapDetector()
    private val matrix = FloatArray(9)
    private var turning = 0f

    /** Recent pointing, for looking up where the arm was just before a snap. Sensor thread only. */
    private val history = ArrayDeque<Pointing>()
    private var lastPublishedNs = 0L

    private val _pointing = MutableStateFlow<Pointing?>(null)
    /** The latest pointing, about 30 times a second. */
    val pointing: StateFlow<Pointing?> = _pointing.asStateFlow()

    /** A snap, with where the arm pointed just before it. */
    data class SnapEvent(val snap: SnapDetector.Snap, val before: Pointing?)

    private val _snaps = MutableSharedFlow<SnapEvent>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val snaps: SharedFlow<SnapEvent> = _snaps.asSharedFlow()

    private val _compassUnreliable = MutableStateFlow(false)
    /** The compass needs calibrating (a figure-eight); pointing will drift until it's done. */
    val compassUnreliable: StateFlow<Boolean> = _compassUnreliable.asStateFlow()

    fun start() {
        if (thread != null || !available) return
        val t = HandlerThread("snapswitch-sensors").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        h.post { detector.reset(); history.clear() }
        sm.registerListener(this, rotation, SensorManager.SENSOR_DELAY_GAME, h)
        sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_FASTEST, h)
        sm.registerListener(this, gyro, SensorManager.SENSOR_DELAY_FASTEST, h)
    }

    fun stop() {
        sm.unregisterListener(this)
        thread?.quitSafely()
        thread = null
        _pointing.value = null
    }

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val snap = detector.onAccel(e.timestamp, v[0], v[1], v[2]) ?: return
                // Samples that queued up while the CPU slept arrive late; never act on an old snap.
                val ageMs = (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1_000_000
                if (ageMs > 400) { Log.i(TAG, "stale snap ignored, age=${ageMs}ms"); return }
                // The snap itself jerks the arm: use where it pointed 80 ms before the jolt.
                val before = history.lastOrNull { it.tNs <= snap.startNs - 80_000_000L }
                Log.i(TAG, "SNAP $snap")
                _snaps.tryEmit(SnapEvent(snap, before))
            }
            Sensor.TYPE_GYROSCOPE -> {
                detector.onGyro(e.timestamp, v[0], v[1], v[2])
                val speed = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                turning += (speed - turning) * 0.05f // about 100 ms at 200 Hz
            }
            else -> {
                SensorManager.getRotationMatrixFromVector(matrix, v)
                // World coordinates of the device's x axis: the first column of the matrix.
                val p = Pointing(e.timestamp, Dir.of(matrix[0], matrix[3], matrix[6]), turning)
                history.addLast(p)
                while (history.isNotEmpty() && p.tNs - history.first().tNs > 2_000_000_000L) history.removeFirst()
                if (p.tNs - lastPublishedNs >= 33_000_000L) {
                    lastPublishedNs = p.tNs
                    _pointing.value = p
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        if (sensor == rotation) _compassUnreliable.value = accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
    }

    private companion object {
        const val TAG = "SNAPSWITCH"
    }
}

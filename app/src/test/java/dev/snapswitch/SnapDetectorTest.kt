package dev.snapswitch

import dev.snapswitch.gesture.SnapDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Replays the recordings in captures/ through the detector. Snaps were recorded on a Pixel
 * Watch 2 with the arm held out (snap01), in varied poses and strengths (snap02), and with the
 * other hand (snap03, which barely moves the watch). snapneg01 is claps, knocks, thigh slaps,
 * setting the arm down, fist bumps and table taps. The rest are Flick's everyday-movement and
 * gesture recordings.
 */
class SnapDetectorTest {
    private val dir = File(System.getProperty("captures.dir") ?: "captures")

    private fun snapsIn(prefix: String): Int {
        val f = dir.listFiles { x -> x.name.startsWith(prefix) }?.singleOrNull()
        assumeTrue("missing capture $prefix", f != null)
        val d = SnapDetector()
        var n = 0
        f!!.useLines { lines ->
            lines.drop(1).forEach { line ->
                val c = line.split(',')
                if (c.size < 5) return@forEach
                val t = c[0].toLong()
                val x = c[2].toFloat(); val y = c[3].toFloat(); val z = c[4].toFloat()
                if (c[1] == "G") d.onGyro(t, x, y, z) else if (d.onAccel(t, x, y, z) != null) n++
            }
        }
        return n
    }

    @Test fun armOutSnaps() = assertTrue("11-12 of 12", snapsIn("snap01_") in 11..12)

    @Test fun variedSnaps() = assertEquals(12, snapsIn("snap02_"))

    @Test fun otherHandSnapsDontRegister() = assertEquals(0, snapsIn("snap03_"))

    @Test fun lookalikesDontTrigger() = assertEquals(0, snapsIn("snapneg01_"))

    @Test fun everydayMovementDoesntTrigger() {
        for (p in listOf("neg01_", "neg02_", "neg03_", "neg04_", "neg05_", "neg06_", "neg07_",
                "flick01_", "flick02_", "pinch01_", "pinch02_", "pinch03_")) {
            assertEquals(p, 0, snapsIn(p))
        }
    }
}

package dev.snapswitch

import dev.snapswitch.aim.Aim
import dev.snapswitch.aim.AimMatcher
import dev.snapswitch.aim.Dir
import dev.snapswitch.aim.Learn
import dev.snapswitch.aim.Sample
import dev.snapswitch.aim.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class AimMatcherTest {
    /** A direction [headingDeg] clockwise from north, [elevDeg] above the horizon. */
    private fun dir(headingDeg: Float, elevDeg: Float = 0f): Dir {
        val h = Math.toRadians(headingDeg.toDouble()); val e = Math.toRadians(elevDeg.toDouble())
        return Dir.of((sin(h) * cos(e)).toFloat(), (cos(h) * cos(e)).toFloat(), sin(e).toFloat())
    }

    private fun sweep(headingDeg: Float, elevDeg: Float = 0f) =
        (-3..3).flatMap { dh -> (-1..1).map { de -> dir(headingDeg + dh, elevDeg + de) } }

    private fun target(id: String, dirs: List<Dir>) = Target(id, id, dirs.map { Sample(it) })

    private val lamp = target("light.lamp", sweep(90f))
    private val tv = target("media_player.tv", sweep(180f, -10f))
    private val reading = target("light.reading", sweep(97f))
    private val m = AimMatcher()

    @Test fun pointsAtTheNearest() {
        val a = m.match(dir(91f), listOf(lamp, tv))
        assertTrue(a is Aim.On && a.target == lamp && a.alternative == null)
    }

    @Test fun farFromEverythingIsNothing() = assertEquals(Aim.Nothing, m.match(dir(300f), listOf(lamp, tv)))

    @Test fun inBetweenIsNear() {
        val a = m.match(dir(90f + 3f + 15f), listOf(lamp, tv))
        assertTrue(a is Aim.Near && a.target == lamp)
    }

    @Test fun closeNeighboursAreOfferedAsAlternatives() {
        val a = m.match(dir(95f), listOf(lamp, tv, reading))
        assertTrue(a is Aim.On)
        a as Aim.On
        assertEquals(setOf(lamp, reading), setOf(a.target, a.alternative))
    }

    @Test fun clearWinnerHasNoAlternative() {
        val a = m.match(dir(87f), listOf(lamp, reading)) as Aim.On
        assertEquals(lamp, a.target)
        assertNull(a.alternative)
    }

    @Test fun holdingStillIsNotASweep() {
        assertTrue(Learn.spreadDeg(List(50) { dir(90f) }) < Learn.MIN_SPREAD_DEG)
        assertTrue(Learn.spreadDeg(sweep(90f)) >= Learn.MIN_SPREAD_DEG)
    }

    @Test fun thinningDropsNearDuplicates() = assertEquals(1, Learn.thin(List(30) { dir(10f) }).size)

    // ---- learning ----

    @Test fun teachingFromASecondSpotAddsToTheFirst() {
        val twice = Learn.teach(lamp, sweep(250f))
        assertTrue(m.match(dir(90f), listOf(twice)) is Aim.On)
        assertTrue(m.match(dir(250f), listOf(twice)) is Aim.On)
    }

    @Test fun aSweepThatAgreesKeepsTheOldDirectionsStrong() {
        val again = Learn.teach(lamp, sweep(91f))
        assertTrue(again.samples.filter { it.dir.angleTo(dir(90f)) < 2f }.all { it.w >= 0.9f })
    }

    @Test fun directionsNoSweepConfirmsFadeButOnlyGently() {
        var t = lamp
        t = Learn.teach(t, sweep(250f))
        // One sweep elsewhere: the first spot still works.
        assertTrue(m.match(dir(90f), listOf(t)) is Aim.On)
        // Many sweeps elsewhere and no use: the first spot weakens, then drops out.
        repeat(12) { t = Learn.teach(t, sweep(250f)) }
        assertTrue(m.match(dir(90f), listOf(t)) !is Aim.On)
        assertTrue(t.samples.none { it.dir.angleTo(dir(90f)) < 5f })
    }

    @Test fun snapsKeepASpotAliveWhileItsInUse() {
        var t = lamp
        repeat(12) {
            t = Learn.teach(t, sweep(250f))
            t = Learn.reinforce(t, dir(90f))
            t = Learn.reinforce(t, dir(91f))
        }
        assertTrue(m.match(dir(90f), listOf(t)) is Aim.On)
    }

    @Test fun aSnapFromJustOutsideExtendsTheTarget() {
        val t = Learn.reinforce(lamp, dir(90f + 3f + 6f))
        assertEquals(lamp.samples.size + 1, t.samples.size)
        assertTrue(m.match(dir(90f + 3f + 6f + 3f), listOf(t)) is Aim.On)
    }

    @Test fun lowConfidenceNeedsMorePrecisePointing() {
        val doubtful = Target("light.x", "X", listOf(Sample(dir(0f), 0.25f)))
        assertTrue(m.match(dir(3f), listOf(doubtful)) is Aim.On)  // 3 + 6 = 9 effective
        assertTrue(m.match(dir(6f), listOf(doubtful)) !is Aim.On) // 6 + 6 = 12 effective
    }

    @Test fun correctingAnAmbiguousAimFavoursTheChoice() {
        val here = dir(94f)
        val (r, w) = Learn.correct(reading, lamp, here)
        val a = m.match(here, listOf(w!!, r))
        assertTrue(a is Aim.On && a.target.entityId == reading.entityId)
    }

    @Test fun firstVersionDataIsMigratedAtFullWeight() {
        val old = Target("light.lamp", "Lamp", legacy = sweep(90f)).migrated()
        assertEquals(sweep(90f).size, old.samples.size)
        assertTrue(old.samples.all { it.w == 1f })
    }
}

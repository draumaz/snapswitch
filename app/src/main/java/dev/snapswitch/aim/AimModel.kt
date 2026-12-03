package dev.snapswitch.aim

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.acos
import kotlin.math.sqrt

/** A unit vector in world coordinates (x east, y north, z up): where the forearm points. */
@Serializable
data class Dir(val x: Float, val y: Float, val z: Float) {
    fun dot(o: Dir): Float = x * o.x + y * o.y + z * o.z

    /** Angle to [o] in degrees. */
    fun angleTo(o: Dir): Float = Math.toDegrees(acos(dot(o).coerceIn(-1f, 1f).toDouble())).toFloat()

    companion object {
        fun of(x: Float, y: Float, z: Float): Dir {
            val n = sqrt(x * x + y * y + z * z).takeIf { it > 1e-6f } ?: return Dir(0f, 0f, 1f)
            return Dir(x / n, y / n, z / n)
        }
    }
}

/** One recorded direction to a device, and how much it's trusted (0..1). */
@Serializable
data class Sample(val dir: Dir, val w: Float = 1f)

/**
 * One device the watch has been taught to point at: the directions recorded while teaching it
 * (from however many spots in the home) and while using it, each with a confidence weight that
 * [Learn] raises when new evidence agrees and lowers when it doesn't.
 */
@Serializable
data class Target(
    val entityId: String,
    val name: String,
    val samples: List<Sample> = emptyList(),
    /** Unweighted directions saved by the first version; read once by [migrated]. */
    @SerialName("directions") val legacy: List<Dir>? = null,
) {
    /** This target with any first-version directions turned into full-weight samples. */
    fun migrated(): Target =
        if (legacy == null) this else copy(samples = samples + legacy.map { Sample(it) }, legacy = null)
}

/** What the arm is pointing at right now. */
sealed interface Aim {
    /** Nothing taught lies near where the arm points. */
    data object Nothing : Aim

    /** Something is near, but not near enough to act on. */
    data class Near(val target: Target, val angle: Float) : Aim

    /**
     * Pointing at [target]. [alternative] is the next closest one when the two are hard to tell
     * apart from here, so the screen can offer it ("…or the reading light?").
     */
    data class On(val target: Target, val angle: Float, val alternative: Target?) : Aim
}

/**
 * Decides which taught target a direction points at. A target's distance is its *effective*
 * angle: the angle to each of its samples plus a penalty for low confidence, at the best sample.
 * A fully trusted sample counts at its true angle; one at half weight has to be pointed at 4°
 * more precisely. So doubtful directions still help, but can't pull the aim on their own.
 */
class AimMatcher(
    /** How close the arm must point (effective angle) to act on a target. */
    val onDeg: Float = 10f,
    /** Close enough to show as a hint, not to act on. */
    val nearDeg: Float = 20f,
    /** Two targets within this many degrees of each other are offered as alternatives. */
    val ambiguousDeg: Float = 4f,
) {
    fun match(dir: Dir, targets: List<Target>): Aim {
        var best: Target? = null
        var bestAngle = Float.MAX_VALUE
        var second: Target? = null
        var secondAngle = Float.MAX_VALUE
        for (t in targets) {
            val a = angleTo(dir, t)
            if (a < bestAngle) {
                second = best; secondAngle = bestAngle
                best = t; bestAngle = a
            } else if (a < secondAngle) {
                second = t; secondAngle = a
            }
        }
        if (best == null || bestAngle > nearDeg) return Aim.Nothing
        if (bestAngle > onDeg) return Aim.Near(best, bestAngle)
        val alt = second?.takeIf { secondAngle <= onDeg + ambiguousDeg && secondAngle - bestAngle < ambiguousDeg }
        return Aim.On(best, bestAngle, alt)
    }

    companion object {
        /** Degrees added to a sample's angle at zero weight (scaled down as weight rises). */
        const val DOUBT_DEG = 8f

        /** [dir]'s effective angle to [target]: the best of its samples, doubt included. */
        fun angleTo(dir: Dir, target: Target): Float {
            var best = Float.MAX_VALUE
            for (s in target.samples) {
                val penalty = (1f - s.w) * DOUBT_DEG
                if (penalty >= best) continue
                val a = dir.angleTo(s.dir) + penalty
                if (a < best) best = a
            }
            return best
        }
    }
}

/**
 * How targets learn. Nothing is ever replaced outright: new evidence raises the weight of the
 * directions it agrees with, and the ones it doesn't slowly lose weight until they drop out.
 *
 * Evidence comes from teaching sweeps, from snaps that worked (the direction the arm pointed just
 * before), and from corrections ("…or the reading light?"). A sweep from another spot in the room
 * legitimately disagrees with the first spot, so disagreement only fades a sample gently; samples
 * that keep getting used are kept strong by the snaps themselves.
 */
object Learn {
    /** Fewer than this many degrees across means the arm held still rather than swept. */
    const val MIN_SPREAD_DEG = 3f

    /** Most samples kept per target; the least trusted go first. */
    const val MAX_SAMPLES = 400

    /** A new direction within this angle of an old sample confirms it. */
    const val AGREE_DEG = 3f

    /** What a re-teach does to old samples it doesn't confirm. */
    const val UNCONFIRMED_DECAY = 0.8f

    /** Samples below this weight are dropped. */
    const val MIN_WEIGHT = 0.15f

    /** Widest angle between any recorded direction and the sweep's mean direction, doubled. */
    fun spreadDeg(dirs: List<Dir>): Float {
        if (dirs.size < 2) return 0f
        val mean = Dir.of(dirs.sumOf { it.x.toDouble() }.toFloat(), dirs.sumOf { it.y.toDouble() }.toFloat(),
            dirs.sumOf { it.z.toDouble() }.toFloat())
        return 2 * dirs.maxOf { it.angleTo(mean) }
    }

    /** Keeps directions at least [minSepDeg] apart: a held pose shouldn't fill the store. */
    fun thin(dirs: List<Dir>, minSepDeg: Float = 0.5f): List<Dir> {
        val kept = ArrayList<Dir>()
        val cos = kotlin.math.cos(Math.toRadians(minSepDeg.toDouble())).toFloat()
        for (d in dirs) if (kept.none { it.dot(d) > cos }) kept += d
        return kept
    }

    /**
     * Folds a teaching sweep into [target]. Old samples the sweep confirms are raised to near
     * full trust; the rest fade by [UNCONFIRMED_DECAY]. The sweep's directions join at full
     * weight, except where an old sample already covers them.
     */
    fun teach(target: Target, sweep: List<Dir>): Target {
        val fresh = thin(sweep)
        val agreeCos = cos(AGREE_DEG)
        val old = target.samples.map { s ->
            if (fresh.any { it.dot(s.dir) > agreeCos }) s.copy(w = maxOf(s.w, 0.9f))
            else s.copy(w = s.w * UNCONFIRMED_DECAY)
        }
        val covered = cos(0.5f)
        val added = fresh.filter { d -> old.none { it.dir.dot(d) > covered } }.map { Sample(it, 1f) }
        return target.copy(samples = prune(old + added))
    }

    /**
     * A snap on [target] worked from [dir] (the user didn't switch it straight back): trust the
     * samples that put the aim there a little more, and if none was close, remember [dir] at
     * modest weight, so the target follows the compass where it drifts.
     */
    fun reinforce(target: Target, dir: Dir): Target {
        val agreeCos = cos(AGREE_DEG)
        var near = false
        val samples = target.samples.map { s ->
            if (s.dir.dot(dir) > agreeCos) { near = true; s.copy(w = minOf(1f, s.w + 0.1f)) } else s
        }
        val closeCos = cos(1.5f)
        val add = if (samples.none { it.dir.dot(dir) > closeCos }) listOf(Sample(dir, if (near) 0.6f else 0.5f)) else emptyList()
        return target.copy(samples = prune(samples + add))
    }

    /** From [dir], the user meant [right], not [wrong]. */
    fun correct(right: Target, wrong: Target?, dir: Dir): Pair<Target, Target?> {
        val agreeCos = cos(AGREE_DEG)
        val r = right.copy(samples = prune(right.samples + Sample(dir, 1f)))
        val w = wrong?.let { t ->
            t.copy(samples = prune(t.samples.map { s -> if (s.dir.dot(dir) > agreeCos) s.copy(w = s.w * 0.5f) else s }))
        }
        return r to w
    }

    private fun prune(samples: List<Sample>): List<Sample> {
        val kept = samples.filter { it.w >= MIN_WEIGHT }
        if (kept.size <= MAX_SAMPLES) return kept
        // Drop the least trusted; among equals, the oldest (earliest in the list).
        val keep = kept.withIndex().sortedWith(compareByDescending<IndexedValue<Sample>> { it.value.w }.thenByDescending { it.index })
            .take(MAX_SAMPLES).map { it.index }.toSortedSet()
        return keep.map { kept[it] }
    }

    private fun cos(deg: Float): Float = kotlin.math.cos(Math.toRadians(deg.toDouble())).toFloat()
}

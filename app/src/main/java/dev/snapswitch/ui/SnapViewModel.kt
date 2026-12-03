package dev.snapswitch.ui

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.snapswitch.SnapApp
import dev.snapswitch.aim.Aim
import dev.snapswitch.aim.AimMatcher
import dev.snapswitch.aim.Dir
import dev.snapswitch.aim.Learn
import dev.snapswitch.aim.Target
import dev.snapswitch.ha.Actions
import dev.snapswitch.ha.EntityState
import dev.snapswitch.sense.Pointing
import dev.snapswitch.sense.Sensing
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the pointing screen shows. */
data class AimUi(
    /** The device the arm is locked on, if any: a snap acts on this. */
    val locked: Target? = null,
    /** Something near the aim but not locked (the status dot warms). */
    val near: Target? = null,
    /** "…or the reading light?": the other candidate when two are hard to tell apart. */
    val alternative: Target? = null,
    /** Armed: a second snap within a few seconds unlocks or opens this. */
    val confirming: Target? = null,
)

/** A short message after a snap or a crown turn. */
data class Feedback(val text: String, val ok: Boolean = true, val id: Long = SystemClock.elapsedRealtime())

/** The teach flow's sweep. */
sealed interface TeachState {
    data object Idle : TeachState
    /** [refining]: the device was taught before, and this sweep adds to what it learned. */
    data class Sweeping(val target: Target, val progress: Float, val refining: Boolean) : TeachState
    data class TooStill(val target: Target) : TeachState
    data class Done(val target: Target) : TeachState
}

class SnapViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        /** How long a teaching sweep records. */
        const val SweepMs = 8_000L
    }

    private val app = application as SnapApp
    val ha = app.ha
    val settings = app.settings
    val targets: StateFlow<List<Target>> = app.targets.targets
    val sensing = Sensing(application)
    private val matcher = AimMatcher()
    val haptics = Haptics(application)

    private val _aim = MutableStateFlow(AimUi())
    val aim: StateFlow<AimUi> = _aim.asStateFlow()

    private val _feedback = MutableStateFlow<Feedback?>(null)
    val feedback: StateFlow<Feedback?> = _feedback.asStateFlow()

    private val _teach = MutableStateFlow<TeachState>(TeachState.Idle)
    val teach: StateFlow<TeachState> = _teach.asStateFlow()

    /** Last time something was locked (elapsedRealtime ms), for keeping the screen on. */
    private val _lastActiveMs = MutableStateFlow(SystemClock.elapsedRealtime())
    val lastActiveMs: StateFlow<Long> = _lastActiveMs.asStateFlow()

    // Lock state, updated with each pointing sample.
    private var lockCandidate: String? = null
    private var lockCandidateSinceNs = 0L
    /** A device picked from "…or X?": stays locked while the arm stays roughly there. */
    private var pickedId: String? = null
    private var pickedDir: Dir? = null
    /** The last target the wrist tap announced, and when it was let go (sensor time). */
    private var tappedId: String? = null
    private var releasedAtNs = 0L

    /** (sensor time, locked entity id) for the last two seconds, to look up the lock at a snap's start. */
    private val lockHistory = ArrayDeque<Pair<Long, String?>>()

    private var confirmJob: Job? = null
    private var teachJob: Job? = null
    private var sweep: MutableList<Dir>? = null

    init {
        viewModelScope.launch { sensing.pointing.collect { p -> if (p != null) onPointing(p) } }
        viewModelScope.launch { sensing.snaps.collect(::onSnap) }
    }

    fun onScreen(visible: Boolean) {
        if (visible) { sensing.start(); ha.start() } else { sensing.stop(); ha.stop(); cancelTeach() }
    }

    override fun onCleared() {
        sensing.stop()
    }

    // ---- pointing ----

    private fun onPointing(p: Pointing) {
        sweep?.add(p.dir)
        val all = targets.value
        val byId = all.associateBy { it.entityId }
        val current = _aim.value.locked

        // Keep a picked alternative while the arm stays within a few degrees of where it was picked.
        val picked = pickedId?.let(byId::get)?.takeIf { pickedDir?.let { d -> p.dir.angleTo(d) <= 6f } == true }
        if (picked == null) { pickedId = null; pickedDir = null }

        val match = matcher.match(p.dir, all)
        var locked: Target? = picked
        if (locked == null && current != null && byId[current.entityId] != null &&
            AimMatcher.angleTo(p.dir, byId.getValue(current.entityId)) <= matcher.onDeg + 4f
        ) {
            // Hysteresis: a locked target holds a little past where it was acquired.
            locked = byId.getValue(current.entityId)
        }
        if (locked == null && match is Aim.On) {
            // Acquire only once the arm has settled on it for a moment.
            if (lockCandidate != match.target.entityId) {
                lockCandidate = match.target.entityId
                lockCandidateSinceNs = p.tNs
            } else if (p.tNs - lockCandidateSinceNs >= 150_000_000L && p.turning < 2.5f) {
                locked = match.target
            }
        }
        if (locked == null && match !is Aim.On) lockCandidate = null

        val alternative = (match as? Aim.On)?.let { m ->
            when {
                locked == null -> null
                m.target.entityId != locked.entityId -> m.target
                else -> m.alternative
            }
        }?.takeIf { picked == null }
        val near = when (match) {
            is Aim.Near -> match.target
            is Aim.On -> match.target
            Aim.Nothing -> null
        }
        if (locked != null) _lastActiveMs.value = SystemClock.elapsedRealtime()
        announceLock(locked?.entityId, current?.entityId, p.tNs)

        lockHistory.addLast(p.tNs to locked?.entityId)
        while (lockHistory.isNotEmpty() && p.tNs - lockHistory.first().first > 2_000_000_000L) lockHistory.removeFirst()

        _aim.value = _aim.value.copy(locked = locked, near = near, alternative = alternative)
    }

    /**
     * One wrist tap when the aim locks onto a device, so you know a snap will land without
     * looking. Losing the lock for a moment and finding the same device again doesn't tap
     * again: only a different device, or the same one after a second away.
     */
    private fun announceLock(locked: String?, previous: String?, tNs: Long) {
        if (locked == previous) return
        if (locked == null) { releasedAtNs = tNs; return }
        if (locked == tappedId && tNs - releasedAtNs < 1_000_000_000L) return
        tappedId = locked
        haptics.lock()
    }

    /**
     * "…or the reading light?": switch to it, and learn from it: this direction means it, and
     * means the device that was locked a little less.
     */
    fun pickAlternative() {
        val alt = _aim.value.alternative ?: return
        val dir = sensing.pointing.value?.dir ?: return
        val wrongId = _aim.value.locked?.entityId
        pickedId = alt.entityId
        pickedDir = dir
        pendingLearn?.cancel() // the last snap may have gone to the wrong one: don't learn from it
        app.targets.update { list ->
            val (right, wrong) = Learn.correct(alt, list.firstOrNull { it.entityId == wrongId }, dir)
            list.map { t -> when (t.entityId) { right.entityId -> right; wrong?.entityId -> wrong ?: t; else -> t } }
        }
        _aim.value = _aim.value.copy(locked = alt, alternative = null)
        tappedId = alt.entityId
        haptics.lock()
    }

    // ---- snapping ----

    private fun onSnap(e: Sensing.SnapEvent) {
        if (settings.paused.value || _teach.value !is TeachState.Idle) return
        // The lock as it was just before the jolt: the snap itself throws the aim off.
        val at = e.snap.startNs - 80_000_000L
        val id = lockHistory.lastOrNull { it.first <= at }?.second ?: lockHistory.firstOrNull()?.second
        val target = targets.value.firstOrNull { it.entityId == id }
        if (target == null) {
            _feedback.value = Feedback("Point at something first", ok = false)
            return
        }
        _lastActiveMs.value = SystemClock.elapsedRealtime()
        val state = ha.entities.value[target.entityId]
        if (state == null || state.isUnavailable) {
            haptics.reject()
            _feedback.value = Feedback(if (state == null) "Not connected" else "${target.name} is unavailable", ok = false)
            return
        }
        val action = Actions.forSnap(state)
        val confirming = _aim.value.confirming
        if (action.needsConfirm && confirming?.entityId != target.entityId) {
            haptics.arm()
            _aim.value = _aim.value.copy(confirming = target)
            _feedback.value = Feedback("Snap again to ${action.label.lowercase().removeSuffix("ing")}")
            confirmJob?.cancel()
            confirmJob = viewModelScope.launch {
                delay(4_000)
                _aim.value = _aim.value.copy(confirming = null)
            }
            return
        }
        confirmJob?.cancel()
        _aim.value = _aim.value.copy(confirming = null)
        learnFromSnap(target.entityId, e.before?.dir, confident = _aim.value.alternative == null)
        haptics.power(action.turnsOn)
        _feedback.value = Feedback("${target.name}: ${action.label}")
        viewModelScope.launch {
            ha.call(target.entityId, action.call, action.predictedState).onFailure { err ->
                haptics.reject()
                _feedback.value = Feedback(err.message ?: "Home Assistant refused", ok = false)
            }
        }
    }

    private var pendingLearn: Job? = null
    private var pendingLearnId: String? = null

    /**
     * Learns from a snap that worked: [dir] is where the arm pointed just before it. Waits a
     * few seconds first: snapping the same device again straight away means it was probably the
     * wrong one (switched straight back), so neither snap teaches anything. Snaps made while
     * two devices were hard to tell apart teach nothing either.
     */
    private fun learnFromSnap(entityId: String, dir: Dir?, confident: Boolean) {
        val undo = pendingLearn?.isActive == true && pendingLearnId == entityId
        pendingLearn?.cancel()
        pendingLearn = null
        if (undo || dir == null || !confident) return
        pendingLearnId = entityId
        pendingLearn = viewModelScope.launch {
            delay(6_000)
            app.targets.update { list -> list.map { if (it.entityId == entityId) Learn.reinforce(it, dir) else it } }
        }
    }

    // ---- crown ----

    private var dialJob: Job? = null
    private var dialLevel: Float? = null
    private var dialEntity: String? = null

    /** The locked device's dial and level, for the crown overlay. */
    fun dialOf(state: EntityState?): Pair<Actions.Dial, Float>? {
        state ?: return null
        val dial = Actions.dialFor(state) ?: return null
        val level = if (dialEntity == state.entityId) dialLevel ?: Actions.dialLevel(state, dial) else Actions.dialLevel(state, dial)
        return dial to level
    }

    /**
     * Turns the locked device's dial by [delta] (a fraction of full scale). Calls go out at most
     * one at a time, the newest level winning, so a fast spin doesn't queue up dozens.
     */
    fun turnCrown(delta: Float): Float? {
        val target = _aim.value.locked ?: return null
        val state = ha.entities.value[target.entityId] ?: return null
        val dial = Actions.dialFor(state) ?: return null
        if (dialEntity != target.entityId) { dialEntity = target.entityId; dialLevel = null }
        val from = dialLevel ?: Actions.dialLevel(state, dial)
        val to = (from + delta).coerceIn(0f, 1f)
        if (to == from) return to
        dialLevel = to
        _lastActiveMs.value = SystemClock.elapsedRealtime()
        if (dialJob?.isActive != true) {
            dialJob = viewModelScope.launch {
                var sent: Float? = null
                while (dialLevel != sent && dialEntity == target.entityId) {
                    val level = dialLevel ?: break
                    sent = level
                    ha.call(target.entityId, Actions.setLevel(dial, level))
                    delay(150)
                }
                delay(1_500) // then follow the real state again
                if (dialJob == coroutineContext[Job]) { dialLevel = null; dialEntity = null }
            }
        }
        return to
    }

    // ---- teaching ----

    /** The last teach request, for "Try again". */
    private var lastTeach: Pair<String, String>? = null

    /**
     * Teaches [entityId]: records where the arm points for [SweepMs] while it sweeps around the
     * device and the user takes a few steps, so the device is known from more than one spot
     * (pointing from elsewhere in the room comes in at a different angle, and the compass reads
     * differently there too). A device taught before is refined, not replaced: see [Learn.teach].
     */
    fun teach(entityId: String, name: String) {
        teachJob?.cancel()
        lastTeach = entityId to name
        val existing = targets.value.firstOrNull { it.entityId == entityId }
        val base = existing?.copy(name = name) ?: Target(entityId, name)
        val refining = existing != null
        teachJob = viewModelScope.launch {
            sweep = null
            _teach.value = TeachState.Sweeping(base, 0f, refining)
            delay(1_000) // time to raise the arm after the tap
            haptics.lock() // recording starts: felt, since the eyes are on the device
            val dirs = mutableListOf<Dir>()
            sweep = dirs
            val start = SystemClock.elapsedRealtime()
            while (true) {
                val t = SystemClock.elapsedRealtime() - start
                _teach.value = TeachState.Sweeping(base, (t / SweepMs.toFloat()).coerceAtMost(1f), refining)
                if (t >= SweepMs) break
                delay(50)
            }
            sweep = null
            if (dirs.size < 10 || Learn.spreadDeg(dirs) < Learn.MIN_SPREAD_DEG) {
                haptics.reject()
                _teach.value = TeachState.TooStill(base)
                return@launch
            }
            // Fold into the latest saved version: snaps may have taught it something meanwhile.
            var taught = base
            app.targets.update { list ->
                val current = list.firstOrNull { it.entityId == entityId }?.copy(name = name) ?: base
                taught = Learn.teach(current, dirs)
                list.filter { it.entityId != entityId } + taught
            }
            haptics.power(true)
            _teach.value = TeachState.Done(taught)
        }
    }

    fun retryTeach() {
        lastTeach?.let { (id, name) -> teach(id, name) }
    }

    fun cancelTeach() {
        teachJob?.cancel()
        sweep = null
        _teach.value = TeachState.Idle
    }

    fun forget(entityId: String) {
        app.targets.update { list -> list.filter { it.entityId != entityId } }
    }

    fun forgetAll() = app.targets.clear()

    fun clearFeedback(id: Long) {
        if (_feedback.value?.id == id) _feedback.value = null
    }
}

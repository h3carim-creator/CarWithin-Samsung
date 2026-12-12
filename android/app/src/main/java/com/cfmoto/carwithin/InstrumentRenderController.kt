package com.cfmoto.carwithin

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Preview-only offscreen scheduler. Explicitly close when the owner is destroyed. */
class InstrumentRenderController : AutoCloseable {
    data class Diagnostics(
        val running: Boolean = false,
        val frames: Long = 0,
        val lastRenderMs: Long = 0,
        val lastFrameAtMs: Long? = null,
        val error: String? = null,
        val targetFps: Int = 2,
        val frameAllocations: Long = 0,
        val frameReuses: Long = 0,
        val peakRenderMs: Long = 0,
        val startedAt: Long = -1L,
        val endedAt: Long = -1L,
        val longestGapMs: Long = 0,
        val lastSuccessAt: Long = -1L,
        val discarded: Long = 0,
        val renderErrors: Long = 0,
        val interrupted: Long = 0,
        val screenOff: Boolean = false,
        val offSince: Long = -1L,
        val offMs: Long = 0,
        val offFrames: Long = 0,
        val history: Map<Long, Long> = emptyMap(),
        val screenEvents: List<String> = emptyList(),
        val wakeRequested: Boolean = false,
        val wakeHeld: Boolean = false,
        val wakeEverHeld: Boolean = false,
        val suspendMs: Long = 0,
        val schedulerPeakMs: Long = 0,
        val stateGapMs: Long = 0,
        val mapGapMs: Long = 0,
        val unchangedSkips: Long = 0,
        val schedulerTicks: Long = 0,
        val stateUpdates: Long = 0,
        val mapUpdates: Long = 0,
        val stateExpiryEvents: Long = 0,
        val incompatibleMaps: Long = 0,
        val degradedFrames: Long = 0,
        val safetyRecoveries: Long = 0,
        val stateExpired: Boolean = false,
        val mapMetrics: InstrumentMapMetrics.Report = InstrumentMapMetrics.Report()
    )

    private val lock = Any()
    private var publishingFrozen = false
    fun freezePublishing(value: Boolean) = synchronized(lock) {
        if (publishingFrozen != value) { publishingFrozen = value; generation++; revision++ }
    }
    private val mapMetrics = InstrumentMapMetrics()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val renderer = InstrumentFrameRenderer()
    private val _diagnostics = MutableStateFlow(Diagnostics())
    val diagnostics = _diagnostics.asStateFlow()
    private var job: Job? = null
    private var closed = false
    private var generation = 0L
    private var session = 0L
    private var state: InstrumentNavigationState? = null
    private var latest: Bitmap? = null
    private var spare: Bitmap? = null
    private var rendering = false
    private var latestMapAt = -1L
    private var map: Bitmap? = null
    private var mapAt = -1L
    private var revision = 0L
    private var renderedRevision = -1L
    private var sleepBaseline = 0L
    private var lastStateUpdate = -1L
    private var latestStateAt = -1L
    private var latestDegraded = false
    private var expired = false
    private var lastMapUpdate = -1L
    fun powerSample(requested: Boolean, held: Boolean) = synchronized(lock) {
        val d = _diagnostics.value
        if (d.running) _diagnostics.value = d.copy(wakeRequested = requested, wakeHeld = held,
            wakeEverHeld = d.wakeEverHeld || held, suspendMs = suspendEstimate())
    }
    private fun suspendEstimate() = (SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() - sleepBaseline).coerceAtLeast(0L)


    /** Submit a stable snapshot; caller must not mutate its collections afterwards. */
    fun submitState(value: InstrumentNavigationState) = synchronized(lock) {
        check(!closed)
        require(value.previewOnly && value.mode == TelemetryMode.PREVIEW)
        require(value.routeSource == InstrumentRouteSource.SIMULATION ||
            value.routeSource == InstrumentRouteSource.UNKNOWN)
        // Never expose an old frame after a source/profile transition.
        if (state?.routeSource != value.routeSource || state?.profile != value.profile ||
            state?.routePoints != value.routePoints || state?.night != value.night ||
            state?.expandMap != value.expandMap || state?.positionReliable != value.positionReliable || state?.guidanceStatus != value.guidanceStatus) {
            map?.recycle(); map = null; mapAt = -1L
            generation++
            latest?.recycle()
            latest = null
        }
        val at = SystemClock.elapsedRealtime()
        val diag = _diagnostics.value
        if (diag.running) _diagnostics.value = diag.copy(stateUpdates = diag.stateUpdates + 1,
            stateGapMs = maxOf(diag.stateGapMs, if (lastStateUpdate >= 0) at - lastStateUpdate else 0L))
        if (expired) {
            expired = false; generation++; revision++; latest?.recycle(); latest = null
            _diagnostics.value = _diagnostics.value.copy(stateExpired = false, safetyRecoveries = _diagnostics.value.safetyRecoveries + 1)
        }
        lastStateUpdate = at
        val next = value.copy(routePoints = value.routePoints.toList())
        if (state != next) { state = next; revision++ }
    }

    fun recordMapExpiry() = synchronized(lock) {
        val d = _diagnostics.value
        if (d.running) { mapMetrics.expired(); _diagnostics.value = d.copy(mapMetrics = mapMetrics.report()) }
    }

    fun recordMapResult(durationMs: Long?, failure: String? = null, rejected: Boolean = false) = synchronized(lock) {
        val d = _diagnostics.value
        if (d.running) {
            mapMetrics.result(durationMs, failure, rejected)
            _diagnostics.value = d.copy(mapMetrics = mapMetrics.report())
        }
    }

    /** Copies caller-owned map; no mutable bitmap crosses threads. */
    fun submitMap(value: Bitmap?, capturedAtMs: Long = -1L, expected: InstrumentNavigationState? = null) = synchronized(lock) {
        check(!closed)
        if (value != null && (expected == null || !compatibleMap(expected) || !InstrumentSafetyPolicy.fresh(SystemClock.elapsedRealtime(), capturedAtMs, InstrumentSafetyPolicy.MAP_MS))) {
            _diagnostics.value = _diagnostics.value.copy(incompatibleMaps = _diagnostics.value.incompatibleMaps + 1)
            return@synchronized
        }
        val copy = value?.takeIf { !it.isRecycled && state?.routeSource == InstrumentRouteSource.SIMULATION }
            ?.copy(Bitmap.Config.ARGB_8888, false)
        if (copy == null && map != null) {
            generation++; latest?.recycle(); latest = null
        }
        if (copy != null && _diagnostics.value.running) {
            val at = SystemClock.elapsedRealtime()
            val diag = _diagnostics.value
            if (lastMapUpdate >= 0) mapMetrics.gap(at - lastMapUpdate)
            _diagnostics.value = diag.copy(mapMetrics = mapMetrics.report(), mapUpdates = diag.mapUpdates + 1,
                mapGapMs = maxOf(diag.mapGapMs, if (lastMapUpdate >= 0) at - lastMapUpdate else 0L))
            lastMapUpdate = at
        }
        map?.recycle(); map = copy; mapAt = if (copy == null) -1L else capturedAtMs
        revision++
    }

    private fun compatibleMap(expected: InstrumentNavigationState): Boolean {
        val s = state ?: return false
        return !expired && InstrumentSafetyPolicy.fresh(SystemClock.elapsedRealtime(), lastStateUpdate, InstrumentSafetyPolicy.STATE_MS) &&
            s.routeSource == expected.routeSource && s.profile == expected.profile && s.routePoints == expected.routePoints &&
            s.night == expected.night && s.expandMap == expected.expandMap && s.positionReliable == expected.positionReliable && s.guidanceStatus == expected.guidanceStatus
    }
    fun hasFreshFrame(): Boolean = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        val at = _diagnostics.value.lastFrameAtMs ?: return@synchronized false
        latest != null && _diagnostics.value.running && InstrumentSafetyPolicy.fresh(now, at, InstrumentSafetyPolicy.FRAME_MS) &&
            (latestDegraded || InstrumentSafetyPolicy.fresh(now, latestStateAt, InstrumentSafetyPolicy.STATE_MS)) &&
            (latestMapAt < 0 || InstrumentSafetyPolicy.fresh(now, latestMapAt, InstrumentSafetyPolicy.MAP_MS))
    }
    fun workerAlive(): Boolean = synchronized(lock) { job?.isActive == true }

    /** 1–10 FPS for this buffered preview; only render changed snapshots. */
    fun start(fps: Int = 2) = synchronized(lock) {
        check(!closed)
        require(fps in 1..10)
        if (job?.isActive == true) return@synchronized
        generation++
        renderedRevision = -1L
        session++
        val token = session
        sleepBaseline = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
        lastStateUpdate = -1L; lastMapUpdate = -1L; expired = false; latestStateAt = -1L; latestDegraded = false
        mapMetrics.reset()
        _diagnostics.value = Diagnostics(running = true, targetFps = fps, startedAt = SystemClock.elapsedRealtime())
        val interval = 1000L / fps
        job = scope.launch {
            var due = SystemClock.elapsedRealtime()
            while (isActive) {
                val started = SystemClock.elapsedRealtime()
                synchronized(lock) {
                    val d = _diagnostics.value
                    if (session == token && d.running) _diagnostics.value = d.copy(
                        schedulerTicks = d.schedulerTicks + 1,
                        schedulerPeakMs = maxOf(d.schedulerPeakMs, (started - due).coerceAtLeast(0L)),
                        suspendMs = suspendEstimate())
                }
                try { renderPending(token) } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    synchronized(lock) { if (session == token && _diagnostics.value.running) { latest?.recycle(); latest = null; _diagnostics.value = _diagnostics.value.copy(error = e.message, lastFrameAtMs = null, renderErrors = _diagnostics.value.renderErrors + 1) } }
                }
                val wait = (interval - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(1L)
                due = SystemClock.elapsedRealtime() + wait
                delay(wait)
            }
        }
    }

    private data class Work(val state: InstrumentNavigationState, val generation: Long, val revision: Long, val map: Bitmap?, val mapAt: Long, val target: Bitmap, val stateAt: Long, val degraded: Boolean)

    private fun renderPending(token: Long) {
        val work = synchronized(lock) {
            if (closed || session != token || !_diagnostics.value.running || rendering || publishingFrozen) return
            val now = SystemClock.elapsedRealtime()
            if (map != null && now - mapAt !in 0L..5000L) {
                mapMetrics.expired()
                _diagnostics.value = _diagnostics.value.copy(mapMetrics = mapMetrics.report())
                map?.recycle(); map = null; mapAt = -1L; revision++; generation++; latest?.recycle(); latest = null
            }
            if (state != null && !expired && !InstrumentSafetyPolicy.fresh(now, lastStateUpdate, InstrumentSafetyPolicy.STATE_MS)) {
                expired = true; generation++; revision++; latest?.recycle(); latest = null
                map?.recycle(); map = null; mapAt = -1L
                _diagnostics.value = _diagnostics.value.copy(stateExpired = true, stateExpiryEvents = _diagnostics.value.stateExpiryEvents + 1)
            }
            if (expired) revision++ // Refresh the explicit unavailable screen, never old guidance.
            if (revision == renderedRevision) {
                val d = _diagnostics.value
                _diagnostics.value = d.copy(unchangedSkips = d.unchangedSkips + 1)
                return
            }
            val original = state ?: return
            val snapshot = if (expired) InstrumentSafetyPolicy.degraded(original, System.currentTimeMillis()) else original
            val d = snapshot.profile.display
            require(d.widthPx in 1..2048 && d.heightPx in 1..2048)
            val reusable = spare?.takeIf { it.width == d.widthPx && it.height == d.heightPx }
            if (reusable == null) spare?.recycle()
            val target = reusable ?: Bitmap.createBitmap(d.widthPx, d.heightPx, Bitmap.Config.ARGB_8888)
            spare = null
            val mapCopy = try { map?.copy(Bitmap.Config.ARGB_8888, false) }
                catch (e: Throwable) { target.recycle(); throw e }
            rendering = true
            val diag = _diagnostics.value
            _diagnostics.value = diag.copy(frameAllocations = diag.frameAllocations + if (reusable == null) 1 else 0,
                frameReuses = diag.frameReuses + if (reusable != null) 1 else 0)
            Work(snapshot, generation, revision, mapCopy, mapAt, target, lastStateUpdate, expired)
        }
        val started = SystemClock.elapsedRealtime()
        var failure: String? = "Render did not complete"
        try { renderer.renderInto(work.state, work.map, work.target); failure = null }
        catch (e: Exception) { failure = e.message ?: e.javaClass.simpleName }
        finally {
            work.map?.recycle()
            synchronized(lock) {
                rendering = false
                val now = SystemClock.elapsedRealtime()
                if (closed || generation != work.generation || !_diagnostics.value.running || publishingFrozen ||
                    (!work.degraded && !InstrumentSafetyPolicy.fresh(now, work.stateAt, InstrumentSafetyPolicy.STATE_MS)) ||
                    (work.map != null && now - work.mapAt !in 0L..5000L)) {
                    work.target.recycle()
                    if (session == token && _diagnostics.value.running && work.map != null && now - work.mapAt !in 0L..5000L) {
                        mapMetrics.expired()
                        _diagnostics.value = _diagnostics.value.copy(mapMetrics = mapMetrics.report())
                    }
                    if (session == token && _diagnostics.value.running) _diagnostics.value = _diagnostics.value.copy(discarded = _diagnostics.value.discarded + 1)
                } else if (failure != null) {
                    work.target.recycle(); latest?.recycle(); latest = null
                    _diagnostics.value = _diagnostics.value.copy(error = failure, lastFrameAtMs = null, renderErrors = _diagnostics.value.renderErrors + 1)
                } else {
                    spare?.recycle(); spare = latest; latest = work.target
                    latestStateAt = work.stateAt; latestDegraded = work.degraded
                    latestMapAt = if (work.map != null) work.mapAt else -1L
                    renderedRevision = work.revision
                    val elapsed = now - started
                    mapMetrics.frame(if (work.map != null) now - work.mapAt else null)
                    val old = _diagnostics.value
                    val minute = (now - old.startedAt) / 60000L
                    val history = (old.history + (minute to ((old.history[minute] ?: 0L) + 1L))).filterKeys { it >= minute - 179L }
                    _diagnostics.value = _diagnostics.value.copy(frames = _diagnostics.value.frames + 1,
                        degradedFrames = old.degradedFrames + if (work.degraded) 1 else 0,
                        lastRenderMs = elapsed, peakRenderMs = maxOf(_diagnostics.value.peakRenderMs, elapsed),
                        lastFrameAtMs = now, error = null, lastSuccessAt = now,
                        longestGapMs = maxOf(old.longestGapMs, now - maxOf(old.startedAt, old.lastSuccessAt)),
                        offFrames = old.offFrames + if (old.screenOff) 1 else 0,
                        history = history, mapMetrics = mapMetrics.report())
                }
            }
        }
    }

    /** Caller owns the copy and must release it after use. No shared mutable frame escapes. */
    fun copyLatestFrame(maxAgeMs: Long = 2000L): Bitmap? = synchronized(lock) {
        require(maxAgeMs >= 0)
        val at = _diagnostics.value.lastFrameAtMs ?: return@synchronized null
        if (!hasFreshFrame() || closed || !_diagnostics.value.running || SystemClock.elapsedRealtime() - at !in 0L..maxAgeMs || (latestMapAt >= 0 && SystemClock.elapsedRealtime() - latestMapAt !in 0L..5000L)) null
        else latest?.copy(Bitmap.Config.ARGB_8888, false)
    }

    fun screenChanged(off: Boolean) = synchronized(lock) {
        val d = _diagnostics.value
        if (!d.running || d.screenOff == off) return@synchronized
        val now = SystemClock.elapsedRealtime()
        _diagnostics.value = d.copy(screenOff = off, offSince = if (off) now else -1L,
            offMs = d.offMs + if (d.screenOff) now - d.offSince else 0L,
            screenEvents = (d.screenEvents + "${now - d.startedAt} ms: ${if (off) "OFF" else "ON"}").takeLast(100))
    }

    // Recover without resetting the session history.
    fun invalidateState() = synchronized(lock) {
        generation++; revision++; state = null
        latest?.recycle(); latest = null
        map?.recycle(); map = null; mapAt = -1L
        _diagnostics.value = _diagnostics.value.copy(lastFrameAtMs = null, interrupted = _diagnostics.value.interrupted + 1)
    }

    /** Stops publication immediately; an in-flight render may finish and is discarded. */
    fun stop() = synchronized(lock) {
        generation++
        job?.cancel()
        job = null
        state = null
        map?.recycle(); map = null; mapAt = -1L
        latest?.recycle()
        latest = null
        spare?.recycle(); spare = null; latestMapAt = -1L
        renderedRevision = -1L
        val d = _diagnostics.value
        if (d.running) {
            val now = SystemClock.elapsedRealtime()
            _diagnostics.value = d.copy(running = false, endedAt = now, lastFrameAtMs = null,
                longestGapMs = maxOf(d.longestGapMs, now - maxOf(d.startedAt, d.lastSuccessAt)),
                offMs = d.offMs + if (d.screenOff) now - d.offSince else 0L,
                offSince = -1L, screenOff = false, wakeHeld = false, suspendMs = suspendEstimate())
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            stop()
            closed = true
            scope.cancel()
        }
        // May wait for an in-flight synchronous render; never hold the controller lock here.
        renderer.close()
    }
}

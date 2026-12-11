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
        val peakRenderMs: Long = 0
    )

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val renderer = InstrumentFrameRenderer()
    private val _diagnostics = MutableStateFlow(Diagnostics())
    val diagnostics = _diagnostics.asStateFlow()
    private var job: Job? = null
    private var closed = false
    private var generation = 0L
    private var state: InstrumentNavigationState? = null
    private var latest: Bitmap? = null
    private var spare: Bitmap? = null
    private var rendering = false
    private var latestMapAt = -1L
    private var map: Bitmap? = null
    private var mapAt = -1L
    private var revision = 0L
    private var renderedRevision = -1L

    /** Submit a stable snapshot; caller must not mutate its collections afterwards. */
    fun submitState(value: InstrumentNavigationState) = synchronized(lock) {
        check(!closed)
        require(value.previewOnly && value.mode == TelemetryMode.PREVIEW)
        require(value.routeSource == InstrumentRouteSource.SIMULATION ||
            value.routeSource == InstrumentRouteSource.UNKNOWN)
        // Never expose an old frame after a source/profile transition.
        if (state?.routeSource != value.routeSource || state?.profile != value.profile ||
            state?.routePoints != value.routePoints || state?.night != value.night ||
            state?.expandMap != value.expandMap || state?.positionReliable != value.positionReliable) {
            map?.recycle(); map = null; mapAt = -1L
            generation++
            latest?.recycle()
            latest = null
        }
        val next = value.copy(routePoints = value.routePoints.toList())
        if (state != next) { state = next; revision++ }
    }

    /** Copies caller-owned map; no mutable bitmap crosses threads. */
    fun submitMap(value: Bitmap?, capturedAtMs: Long = -1L) = synchronized(lock) {
        check(!closed)
        val copy = value?.takeIf { !it.isRecycled && state?.routeSource == InstrumentRouteSource.SIMULATION }
            ?.copy(Bitmap.Config.ARGB_8888, false)
        map?.recycle(); map = copy; mapAt = capturedAtMs
        revision++
    }

    /** 1–10 FPS for this buffered preview; only render changed snapshots. */
    fun start(fps: Int = 2) = synchronized(lock) {
        check(!closed)
        require(fps in 1..10)
        if (job?.isActive == true) return@synchronized
        generation++
        renderedRevision = -1L
        _diagnostics.value = Diagnostics(running = true, targetFps = fps)
        val interval = 1000L / fps
        job = scope.launch {
            while (isActive) {
                val started = SystemClock.elapsedRealtime()
                try { renderPending() } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    synchronized(lock) { latest?.recycle(); latest = null; _diagnostics.value = _diagnostics.value.copy(error = e.message, lastFrameAtMs = null) }
                }
                delay((interval - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(1L))
            }
        }
    }

    private data class Work(val state: InstrumentNavigationState, val generation: Long, val revision: Long, val map: Bitmap?, val mapAt: Long, val target: Bitmap)

    private fun renderPending() {
        val work = synchronized(lock) {
            if (closed || !_diagnostics.value.running || rendering) return
            val now = SystemClock.elapsedRealtime()
            if (map != null && now - mapAt !in 0L..5000L) {
                map?.recycle(); map = null; mapAt = -1L; revision++
            }
            if (revision == renderedRevision) return
            val snapshot = state ?: return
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
            Work(snapshot, generation, revision, mapCopy, mapAt, target)
        }
        val started = SystemClock.elapsedRealtime()
        var failure: String? = null
        try { renderer.renderInto(work.state, work.map, work.target) }
        catch (e: Exception) { failure = e.message ?: e.javaClass.simpleName }
        finally {
            work.map?.recycle()
            synchronized(lock) {
                rendering = false
                val now = SystemClock.elapsedRealtime()
                if (closed || generation != work.generation || !_diagnostics.value.running ||
                    (work.map != null && now - work.mapAt !in 0L..5000L)) {
                    work.target.recycle()
                } else if (failure != null) {
                    work.target.recycle(); latest?.recycle(); latest = null
                    _diagnostics.value = _diagnostics.value.copy(error = failure, lastFrameAtMs = null)
                } else {
                    spare?.recycle(); spare = latest; latest = work.target
                    latestMapAt = if (work.map != null) work.mapAt else -1L
                    renderedRevision = work.revision
                    val elapsed = now - started
                    _diagnostics.value = _diagnostics.value.copy(frames = _diagnostics.value.frames + 1,
                        lastRenderMs = elapsed, peakRenderMs = maxOf(_diagnostics.value.peakRenderMs, elapsed),
                        lastFrameAtMs = now, error = null)
                }
            }
        }
    }

    /** Caller owns the copy and must release it after use. No shared mutable frame escapes. */
    fun copyLatestFrame(maxAgeMs: Long = 2000L): Bitmap? = synchronized(lock) {
        require(maxAgeMs >= 0)
        val at = _diagnostics.value.lastFrameAtMs ?: return@synchronized null
        if (closed || !_diagnostics.value.running || SystemClock.elapsedRealtime() - at !in 0L..maxAgeMs || (latestMapAt >= 0 && SystemClock.elapsedRealtime() - latestMapAt !in 0L..5000L)) null
        else latest?.copy(Bitmap.Config.ARGB_8888, false)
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
        _diagnostics.value = _diagnostics.value.copy(running = false, lastFrameAtMs = null)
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

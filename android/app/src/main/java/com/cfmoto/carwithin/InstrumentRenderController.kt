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
        val error: String? = null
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
        state = value.copy(routePoints = value.routePoints.toList())
        revision++
    }

    /** Copies caller-owned map; no mutable bitmap crosses threads. */
    fun submitMap(value: Bitmap?, capturedAtMs: Long = -1L) = synchronized(lock) {
        check(!closed)
        val copy = value?.takeIf { !it.isRecycled && state?.routeSource == InstrumentRouteSource.SIMULATION }
            ?.copy(Bitmap.Config.ARGB_8888, false)
        map?.recycle(); map = copy; mapAt = capturedAtMs
        revision++
    }

    /** 1–5 FPS for this allocation-based prototype; only render changed snapshots. */
    fun start(fps: Int = 2) = synchronized(lock) {
        check(!closed)
        require(fps in 1..5)
        if (job?.isActive == true) return@synchronized
        generation++
        renderedRevision = -1L
        _diagnostics.value = Diagnostics(running = true)
        val interval = 1000L / fps
        job = scope.launch {
            while (isActive) {
                val started = SystemClock.elapsedRealtime()
                renderPending()
                delay((interval - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(1L))
            }
        }
    }

    private data class Work(val state: InstrumentNavigationState, val generation: Long, val revision: Long, val map: Bitmap?)

    private fun renderPending() {
        val work = synchronized(lock) {
            if (closed || !_diagnostics.value.running || revision == renderedRevision) null
            else state?.let { Work(it, generation, revision, map?.takeIf { SystemClock.elapsedRealtime() - mapAt in 0L..5000L }?.copy(Bitmap.Config.ARGB_8888, false)) }
        } ?: return
        val started = SystemClock.elapsedRealtime()
        val frame = try {
            renderer.render(work.state, work.map)
        } catch (e: Exception) {
            synchronized(lock) {
                if (!closed && generation == work.generation && _diagnostics.value.running) {
                    renderedRevision = work.revision
                    latest?.recycle()
                    latest = null
                    _diagnostics.value = _diagnostics.value.copy(error = e.message ?: e.javaClass.simpleName, lastFrameAtMs = null)
                }
            }
            return
        } finally {
            work.map?.recycle()
        }
        synchronized(lock) {
            if (closed || generation != work.generation || !_diagnostics.value.running) {
                frame.recycle()
                return
            }
            latest?.recycle()
            latest = frame
            renderedRevision = work.revision
            val now = SystemClock.elapsedRealtime()
            _diagnostics.value = _diagnostics.value.copy(
                frames = _diagnostics.value.frames + 1,
                lastRenderMs = now - started,
                lastFrameAtMs = now,
                error = null
            )
        }
    }

    /** Caller owns the copy and must release it after use. No shared mutable frame escapes. */
    fun copyLatestFrame(maxAgeMs: Long = 2000L): Bitmap? = synchronized(lock) {
        require(maxAgeMs >= 0)
        val at = _diagnostics.value.lastFrameAtMs ?: return@synchronized null
        if (closed || !_diagnostics.value.running || SystemClock.elapsedRealtime() - at > maxAgeMs) null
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

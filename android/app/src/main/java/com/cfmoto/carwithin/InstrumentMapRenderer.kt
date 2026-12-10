package com.cfmoto.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter

/** Preview-only base map. All methods and callbacks run on the main thread. */
class InstrumentMapRenderer(context: Context) : AutoCloseable {
    data class Request(
        val latitude: Double,
        val longitude: Double,
        val zoom: Double = 16.0,
        val bearing: Double = 0.0,
        val expanded: Boolean = false
    ) {
        init {
            require(latitude.isFinite() && latitude in -85.0..85.0)
            require(longitude.isFinite() && longitude in -180.0..180.0)
            require(zoom.isFinite() && zoom in 0.0..20.0)
            require(bearing.isFinite() && bearing >= 0.0 && bearing < 360.0)
        }
        val width: Int get() = 544
        val height: Int get() = if (expanded) 229 else 205
    }
    sealed class Result {
        data class Ready(val request: Request, val bitmap: Bitmap, val capturedAtMs: Long) : Result()
        data class Failed(val request: Request, val message: String) : Result()
    }
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var snapshotter: MapSnapshotter? = null
    private var size: Pair<Int, Int>? = null
    private var generation = 0L
    private var busy = false
    private var closed = false
    private var lastStart = -1000L
    private var timeout: Runnable? = null

    private fun mainThread() = check(Looper.myLooper() == Looper.getMainLooper())

    /** Returns false when busy, closed or throttled. Caller may retry with latest request.
     * A Ready bitmap is owned by the caller; do not recycle while a View draws it.
     */
    fun render(request: Request, callback: (Result) -> Unit): Boolean {
        mainThread()
        val now = SystemClock.elapsedRealtime()
        if (closed || busy || now - lastStart < 1000L) return false
        lastStart = now
        busy = true
        val token = ++generation
        fun finish(result: Result) {
            if (closed || token != generation || !busy) return
            timeout?.let { handler.removeCallbacks(it) }
            timeout = null
            busy = false
            callback(result)
        }
        try {
            MapLibre.getInstance(app)
            val camera = CameraPosition.Builder()
                .target(LatLng(request.latitude, request.longitude))
                .zoom(request.zoom).bearing(request.bearing).tilt(0.0).build()
            val dimensions = request.width to request.height
            if (snapshotter == null || size != dimensions) {
                snapshotter?.cancel()
                snapshotter = null
                size = null
                snapshotter = MapSnapshotter(app, MapSnapshotter.Options(request.width, request.height)
                    .withPixelRatio(1f)
                    .withStyleBuilder(Style.Builder().fromUri(STYLE_URL))
                    .withCameraPosition(camera))
                size = dimensions
            } else {
                snapshotter!!.setCameraPosition(camera)
            }
            val task = Runnable {
                if (token == generation && busy && !closed) {
                    cancel()
                    callback(Result.Failed(request, "Map rendering timed out"))
                }
            }
            timeout = task
            handler.postDelayed(task, 15000L)
            snapshotter!!.start({ snapshot ->
                finish(Result.Ready(request, snapshot.bitmap, SystemClock.elapsedRealtime()))
            }, { error ->
                finish(Result.Failed(request, error.toString()))
            })
        } catch (e: Exception) {
            if (token == generation && busy) {
                cancel()
                callback(Result.Failed(request, e.message ?: "Map rendering failed"))
            }
        }
        return true
    }

    /** Invalidates pending callbacks. Use when leaving preview or changing source. */
    fun cancel() {
        mainThread()
        generation++
        busy = false
        timeout?.let { handler.removeCallbacks(it) }
        timeout = null
        val old = snapshotter
        snapshotter = null
        size = null
        old?.cancel()
    }

    override fun close() {
        mainThread()
        if (closed) return
        closed = true
        cancel()
    }

    companion object {
        const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
        const val ATTRIBUTION = "OpenFreeMap | © OpenMapTiles | © OpenStreetMap contributors"
    }
}

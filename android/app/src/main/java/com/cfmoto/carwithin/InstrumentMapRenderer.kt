package com.cfmoto.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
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
        val expanded: Boolean = false,
        val route: List<InstrumentPosition> = emptyList(),
        val position: InstrumentPosition? = null,
        val positionReliable: Boolean = false,
        val heading: Float? = null,
        val night: Boolean = false,
        val performance: InstrumentMapPerformance = InstrumentMapPerformance.PERFORMANCE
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
        data class Ready(val request: Request, val bitmap: Bitmap, val capturedAtMs: Long, val renderDurationMs: Long) : Result()
        data class Failed(val request: Request, val message: String) : Result()
    }
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var snapshotter: MapSnapshotter? = null
    private var size: Pair<Int, Int>? = null
    private var styleNight: Boolean? = null
    private var generation = 0L
    private var busy = false
    private var closed = false
    private var lastStart = -1000L
    private var timeout: Runnable? = null
    private var retryAfter = 0L

    private fun mainThread() = check(Looper.myLooper() == Looper.getMainLooper())

    /** Returns false when busy, closed or throttled. Caller may retry with latest request.
     * A Ready bitmap is owned by the caller; do not recycle while a View draws it.
     */
    fun render(request: Request, fault: InstrumentFault = InstrumentFault.NONE, callback: (Result) -> Unit): Boolean {
        mainThread()
        val now = SystemClock.elapsedRealtime()
        if (closed || busy || now < retryAfter || now - lastStart < request.performance.intervalMs) return false
        lastStart = now
        busy = true
        val token = ++generation
        fun finish(result: Result) {
            if (closed || token != generation || !busy) return
            timeout?.let { handler.removeCallbacks(it) }
            timeout = null
            busy = false
            if (result is Result.Failed) retryAfter = SystemClock.elapsedRealtime() + 1000L
            callback(result)
        }
        if (fault == InstrumentFault.FAILURE) {
            finish(Result.Failed(request, "Injected snapshot failure"))
            return true
        }
        if (fault == InstrumentFault.TIMEOUT) {
            val task = Runnable {
                if (token == generation && busy && !closed) {
                    cancel()
                    retryAfter = SystemClock.elapsedRealtime() + 1000L
                    callback(Result.Failed(request, "Map rendering timed out"))
                }
            }
            timeout = task
            handler.postDelayed(task, 15000L)
            return true
        }
        try {
            MapLibre.getInstance(app)
            val camera = CameraPosition.Builder()
                .target(LatLng(request.latitude, request.longitude))
                .zoom(request.zoom).bearing(request.bearing).tilt(0.0).build()
            val dimensions = request.width to request.height
            if (snapshotter == null || size != dimensions || styleNight != request.night) {
                snapshotter?.cancel()
                snapshotter = null
                size = null
                snapshotter = MapSnapshotter(app, MapSnapshotter.Options(request.width, request.height)
                    .withPixelRatio(1f)
                    // Keep native attribution on SDK 11.13.5; hide only the logo.
                    .withLogo(false)
                    .withStyleBuilder(Style.Builder().fromUri(if (request.night) NIGHT_STYLE_URL else STYLE_URL))
                    .withCameraPosition(camera))
                size = dimensions
                styleNight = request.night
            } else {
                snapshotter!!.setCameraPosition(camera)
            }
            val task = Runnable {
                if (token == generation && busy && !closed) {
                    cancel()
                    retryAfter = SystemClock.elapsedRealtime() + 1000L
                    callback(Result.Failed(request, "Map rendering timed out"))
                }
            }
            timeout = task
            handler.postDelayed(task, 15000L)
            snapshotter!!.start({ snapshot ->
                if (!closed && token == generation && busy) {
                    try {
                        val bitmap = snapshot.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                            ?: error("Cannot copy map bitmap")
                        try { drawOverlay(bitmap, request) { point ->
                            snapshot.pixelForLatLng(LatLng(point.latitude, point.longitude))
                        }
                        } catch (e: Throwable) { bitmap.recycle(); throw e }
                        finish(Result.Ready(request, bitmap, now, SystemClock.elapsedRealtime() - now))
                    } catch (e: Exception) {
                        finish(Result.Failed(request, e.message ?: "Map overlay failed"))
                    }
                }
            }, { error ->
                finish(Result.Failed(request, error.toString()))
            })
        } catch (e: Exception) {
            if (token == generation && busy) {
                cancel()
                retryAfter = SystemClock.elapsedRealtime() + 1000L
                callback(Result.Failed(request, e.message ?: "Map rendering failed"))
            }
        }
        return true
    }

    private fun drawOverlay(bitmap: Bitmap, request: Request,
        project: (InstrumentPosition) -> android.graphics.PointF) {
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun valid(p: InstrumentPosition) = p.latitude.isFinite() && p.longitude.isFinite() &&
            p.latitude in -85.0..85.0 && p.longitude in -180.0..180.0
        val path = Path()
        // Conservative geographic prefilter: generous margin around the rotated viewport.
        // At low zoom or near the antimeridian, keep all segments.
        val span = 360.0 * kotlin.math.hypot(bitmap.width.toDouble(), bitmap.height.toDouble()) /
            (256.0 * Math.pow(2.0, request.zoom)) * 2.0
        val filter = request.zoom >= 10.0 && kotlin.math.abs(request.longitude) + span < 180.0
        fun visibleSegment(a: InstrumentPosition, b: InstrumentPosition): Boolean = !filter ||
            (minOf(a.latitude,b.latitude) <= request.latitude + span && maxOf(a.latitude,b.latitude) >= request.latitude - span &&
             minOf(a.longitude,b.longitude) <= request.longitude + span && maxOf(a.longitude,b.longitude) >= request.longitude - span)
        var connected = false
        var previous: InstrumentPosition? = null
        for (point in request.route) {
            if (!valid(point)) { previous = null; connected = false; continue }
            val prior = previous
            previous = point
            if (prior == null || kotlin.math.abs(point.longitude - prior.longitude) > 180.0 || !visibleSegment(prior, point)) {
                connected = false; continue
            }
            val pixel = project(point)
            if (!pixel.x.isFinite() || !pixel.y.isFinite()) { connected = false; continue }
            if (!connected) {
                val start = project(prior)
                if (!start.x.isFinite() || !start.y.isFinite()) continue
                path.moveTo(start.x, start.y)
            }
            path.lineTo(pixel.x, pixel.y)
            connected = true
        }
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = Color.rgb(24, 44, 65)
        paint.strokeWidth = 10f
        canvas.drawPath(path, paint)
        paint.color = Color.rgb(53, 134, 238)
        paint.strokeWidth = 6f
        canvas.drawPath(path, paint)
        request.position?.takeIf { valid(it) }?.let { position ->
            val pixel = project(position)
            if (pixel.x.isFinite() && pixel.y.isFinite()) {
                canvas.save()
                canvas.translate(pixel.x, pixel.y)
                val heading = request.heading?.takeIf { it.isFinite() && it >= 0f && it < 360f }
                val directional = request.positionReliable && heading != null
                if (directional) canvas.rotate((heading!!.toDouble() - request.bearing).toFloat())
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                canvas.drawCircle(0f, 0f, 12f, paint)
                paint.color = if (request.positionReliable) Color.rgb(53, 134, 238) else Color.GRAY
                if (directional) {
                    val arrow = Path().apply { moveTo(0f, -15f); lineTo(9f, 9f); lineTo(0f, 5f); lineTo(-9f, 9f); close() }
                    canvas.drawPath(arrow, paint)
                } else canvas.drawCircle(0f, 0f, 8f, paint)
                canvas.restore()
            }
        }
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
        const val NIGHT_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"
        const val ATTRIBUTION = "OpenFreeMap | © OpenMapTiles | © OpenStreetMap contributors"
    }
}

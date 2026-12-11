package com.cfmoto.carwithin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color

/** Offscreen renderer. No View, MediaProjection, encoder or network dependency.
 * Each returned bitmap belongs to the caller and must not be recycled while in use.
 * This initial implementation deliberately uses independent frames for safe ownership.
 */
class InstrumentFrameRenderer : AutoCloseable {
    private val renderer = InstrumentNavigationRenderer()
    private var closed = false

    /** Render a preview frame only. Real vehicle output requires a separate validated pipeline.
     * The caller must keep mapBitmap valid and unchanged throughout this synchronous call.
     */
    @Synchronized
    fun render(state: InstrumentNavigationState, mapBitmap: Bitmap? = null): Bitmap {
        check(!closed) { "Frame renderer is closed" }
        require(state.previewOnly && state.mode == TelemetryMode.PREVIEW) {
            "Only preview frames are enabled at this stage"
        }
        require(state.routeSource == InstrumentRouteSource.SIMULATION ||
            state.routeSource == InstrumentRouteSource.UNKNOWN) { "Real route not allowed in preview renderer" }
        val display = state.profile.display
        val width = display.widthPx
        val height = display.heightPx
        require(width in 1..2048 && height in 1..2048) { "Invalid frame dimensions" }
        val map = mapBitmap?.takeIf {
            state.routeSource == InstrumentRouteSource.SIMULATION && !it.isRecycled
        }
        val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(frame)
            canvas.drawColor(Color.BLACK)
            renderer.draw(canvas, width, height, state, map)
            return frame
        } catch (failure: Throwable) {
            frame.recycle()
            throw failure
        }
    }

    /** Returned frames remain caller-owned after close. */
    @Synchronized
    override fun close() {
        closed = true
    }
}

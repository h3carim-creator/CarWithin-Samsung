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
        val d = state.profile.display
        require(d.widthPx in 1..2048 && d.heightPx in 1..2048)
        val frame = Bitmap.createBitmap(d.widthPx, d.heightPx, Bitmap.Config.ARGB_8888)
        try { renderInto(state, mapBitmap, frame); return frame }
        catch (failure: Throwable) { frame.recycle(); throw failure }
    }

    /** Caller exclusively owns target during rendering. */
    @Synchronized
    fun renderInto(state: InstrumentNavigationState, mapBitmap: Bitmap?, target: Bitmap) {
        check(!closed)
        require(state.previewOnly && state.mode == TelemetryMode.PREVIEW)
        require(state.routeSource == InstrumentRouteSource.SIMULATION || state.routeSource == InstrumentRouteSource.UNKNOWN)
        val d = state.profile.display
        require(d.widthPx in 1..2048 && d.heightPx in 1..2048)
        require(!target.isRecycled && target.isMutable && target.config == Bitmap.Config.ARGB_8888 && target.width == d.widthPx && target.height == d.heightPx)
        val map = mapBitmap?.takeIf { state.routeSource == InstrumentRouteSource.SIMULATION && !it.isRecycled }
        val canvas = Canvas(target)
        canvas.drawColor(Color.BLACK)
        renderer.draw(canvas, target.width, target.height, state, map)
    }

    /** Returned frames remain caller-owned after close. */
    @Synchronized
    override fun close() {
        closed = true
    }
}

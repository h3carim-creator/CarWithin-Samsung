package com.cfmoto.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/** 本发行版仅支持春风 450CLC 3.5 寸圆屏仪表。 */
internal enum class InstrumentModel(val title: String, val profile: StreamProfile) {
    CFMOTO_CLC("春风450CL-C", StreamProfile.cfmoto35());

    fun matches(name: String?) = DeviceCatalog.cfmotoCandidate(name)
}

/** The decoder owns its input bitmap. Copy once only for an active instrument output. */
internal class VideoPreview {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var serial = 0L
    // Car+ 画面四边边距（输出坐标像素）。改动时递增 serial 触发重绘。
    @Volatile private var marginL = 0; @Volatile private var marginT = 0
    @Volatile private var marginR = 0; @Volatile private var marginB = 0
    // 画面缩放（百分比，50–200；100=恰好填满边距安全区）。与边距共用同一 serial 触发重绘。
    @Volatile private var zoom = 100
    // 画面位移（-100–100，百分比；正值=画面往右/往下移动）。与边距共用同一 serial 触发重绘。
    @Volatile private var offsetX = 0
    @Volatile private var offsetY = 0
    // Native screen capture is usually portrait; fit the complete phone screen into the
    // nearly-square CFMOTO canvas instead of cropping away the map controls and route.
    @Volatile private var fitSource = false

    @Synchronized
    fun setFitSource(enabled: Boolean) {
        fitSource = enabled
        serial++
    }

    @Synchronized
    fun setMargins(l: Int, t: Int, r: Int, b: Int) {
        marginL = l; marginT = t; marginR = r; marginB = b; serial++
    }

    @Synchronized
    fun setZoom(value: Int) {
        zoom = value.coerceIn(50, 200)
        serial++
    }

    @Synchronized
    fun setOffset(x: Int, y: Int) {
        offsetX = x.coerceIn(-100, 100)
        offsetY = y.coerceIn(-100, 100)
        serial++
    }

    fun invalidateMargins() { synchronized(this) { serial++ } }

    @Synchronized
    fun update(frame: Bitmap) {
        val previous = bitmap
        val target = if (previous?.width == frame.width && previous.height == frame.height) {
            previous
        } else {
            previous?.recycle()
            Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
        }
        Canvas(target).drawBitmap(frame, 0f, 0f, paint)
        serial++
    }

    @Synchronized
    fun clear() {
        bitmap?.recycle()
        bitmap = null
        serial++
    }

    @Volatile private var testBitmap: Bitmap? = null

    /** 没有实时画面时用彩条测试图当画面源，保证边距调节同样能看到画面缩放。 */
    private fun testFrame(w: Int, h: Int): Bitmap {
        val cur = testBitmap
        if (cur != null && cur.width == w && cur.height == h) return cur
        val b = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        c.drawColor(Color.BLACK)
        val cols = intArrayOf(0xFFEAEAEA.toInt(), 0xFFFFE04D.toInt(), 0xFF4DE1E1.toInt(),
            0xFF4DDD7A.toInt(), 0xFFE04DE0.toInt(), 0xFFE04D4D.toInt(), 0xFF4D7DE0.toInt())
        val barH = b.height * 0.28f
        cols.forEachIndexed { i, col ->
            p.color = col
            c.drawRect(b.width * i / cols.size.toFloat(), 0f, b.width * (i + 1) / cols.size.toFloat(), barH, p)
        }
        p.color = 0xFF16233B.toInt()
        c.drawRect(0f, barH, b.width.toFloat(), b.height.toFloat(), p)
        p.color = 0x33FFFFFF
        c.drawRect(b.width * 0.08f, b.height * 0.42f, b.width * 0.63f, b.height * 0.52f, p)
        c.drawRect(b.width * 0.08f, b.height * 0.60f, b.width * 0.465f, b.height * 0.70f, p)
        testBitmap = b
        return b
    }

    /**
     * 边距页预览：把当前帧（无实时画面则用内置标定图）按真实投屏逻辑画到 canvas。
     * 与 source().draw() 同一套算法：黑底 + 边距内缩 + 画面等比裁切填满 + 缩放。
     * 因此无论 CarLife 是否连接，调边距/缩放都能看到画面大小变化。
     */
    @Synchronized
    fun renderFrame(canvas: Canvas, ml: Int, mt: Int, mr: Int, mb: Int, canvasW: Int, canvasH: Int) {
        val picture = bitmap ?: testFrame(canvasW, canvasH)
        drawCropped(canvas, picture, ml, mt, mr, mb, zoom, offsetX, offsetY,
            canvasW.toFloat(), canvasH.toFloat(), paint)
    }

    /**
     * 统一的"边距 + 缩放"画面合成，投屏编码与边距页预览共用，保证所见即所得。
     *
     * 步骤：① 黑底；② 中间矩形按四边边距内缩得到安全区；③ Car+ 画面按安全区宽高比
     * 等比居中裁切（不变形）；④ 以安全区中心为锚点按 zoom 缩放显示矩形——
     * 100% 恰好填满安全区，>100% 放大（超出安全区部分被裁掉），<100% 缩小（安全区内四周露黑）。
     */
    private fun drawCropped(
        canvas: Canvas, picture: Bitmap,
        ml: Int, mt: Int, mr: Int, mb: Int, zoom: Int, offsetX: Int, offsetY: Int,
        w: Float, h: Float, paint: Paint,
    ) {
        canvas.drawColor(Color.BLACK)
        val dstL = ml.toFloat().coerceAtLeast(0f)
        val dstT = mt.toFloat().coerceAtLeast(0f)
        val dstR = (w - mr).coerceAtLeast(dstL + 1f)
        val dstB = (h - mb).coerceAtLeast(dstT + 1f)
        val dstW = dstR - dstL
        val dstH = dstB - dstT
        if (fitSource) {
            val scale = minOf(dstW / picture.width.toFloat(), dstH / picture.height.toFloat()) * (zoom / 100f)
            val drawW = picture.width * scale
            val drawH = picture.height * scale
            val cx = (dstL + dstR) / 2f + offsetX / 100f * dstW
            val cy = (dstT + dstB) / 2f + offsetY / 100f * dstH
            canvas.drawBitmap(picture, null,
                RectF(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f), paint)
            return
        }
        val pAspect = picture.width.toFloat() / picture.height
        val dAspect = dstW / dstH
        val src = android.graphics.Rect()
        if (pAspect > dAspect) {
            val sh = picture.height
            val sw = (sh * dAspect).toInt().coerceAtLeast(1)
            val sx = (picture.width - sw) / 2
            src.set(sx, 0, sx + sw, sh)
        } else {
            val sw = picture.width
            val sh = (sw / dAspect).toInt().coerceAtLeast(1)
            val sy = (picture.height - sh) / 2
            src.set(0, sy, sw, sy + sh)
        }
        // 安全区中心为锚点，按缩放比例扩展/收缩显示矩形；再叠加画面位移。
        // 位移 -100~100 表示相对安全区宽/高的百分比：+100 = 画面右/下移一个安全区宽/高。
        val scale = zoom / 100f
        val cx = (dstL + dstR) / 2f + offsetX / 100f * dstW
        val cy = (dstT + dstB) / 2f + offsetY / 100f * dstH
        val halfW = dstW * scale / 2f
        val halfH = dstH * scale / 2f
        // 位移/放大后超出画布的部分自然被裁掉；缩小时四周保留黑底。
        canvas.drawBitmap(picture, src, RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH), paint)
    }

    fun source(profile: StreamProfile): MirrorSession.FrameSource = object : MirrorSession.FrameSource {
        private var drawn = -1L
        private var fresh = false
        private var updates = 0L

        override fun draw(canvas: Canvas, paint: Paint, frame: Int): Boolean = synchronized(this@VideoPreview) {
            val picture = bitmap ?: return@synchronized false
            if (drawn != serial) {
                // 春风圆屏：画布整幅送给仪表，四边边距内缩 + 画面等比裁切填满 + 缩放，
                // 与边距页预览共用 drawCropped，确保所见即所得。
                drawCropped(canvas, picture, marginL, marginT, marginR, marginB, zoom, offsetX, offsetY,
                    canvas.width.toFloat(), canvas.height.toFloat(), this@VideoPreview.paint)
                drawn = serial
                fresh = true
                updates++
            }
            true
        }

        override fun hasFreshFrame(): Boolean = synchronized(this@VideoPreview) {
            bitmap != null && (drawn != serial || fresh)
        }
        override fun freshFrame() = fresh
        override fun freshFrames() = updates
        override fun submitted() { fresh = false }
    }
}

internal class InstrumentOutput(
    context: Context,
    route: P2pController.Route,
    profile: StreamProfile,
    preview: VideoPreview?,
    testMode: Int = MirrorSession.TEST_CALIBRATION,
    onStatus: (String) -> Unit,
    onLog: (String) -> Unit,
    onFinished: () -> Unit,
) {
    private val session = MirrorSession(context, route, null, false, profile, preview?.source(profile), testMode, object : MirrorSession.Listener {
        override fun log(message: String) {
            if (!message.startsWith("FPS：") && !message.startsWith("手机耗时") &&
                !message.startsWith("新来源帧") && !message.startsWith("封包/发送") &&
                !message.startsWith("节奏：") && !message.startsWith("RTCP #") &&
                !message.startsWith("KCP待确认")) onLog(message)
        }
        override fun stats(message: String) = onStatus(message)
        override fun finished() = onFinished()
    })

    fun run() = session.run()
    fun stop() = session.stop()

    companion object {
        const val WIDTH = 848
        const val HEIGHT = 480
        const val FPS = 20
    }
}

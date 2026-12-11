package com.cfmoto.carwithin

import android.content.Context
import android.graphics.*
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/** Phone preview only. The renderer is independent of View and accepts a caller-owned map bitmap. */
class InstrumentNavigationView(context: Context) : View(context) {
    private val renderer = InstrumentNavigationRenderer()
    private var snapshot: InstrumentNavigationState? = null
    private var map: Bitmap? = null
    var showSafeArea: Boolean = false
        set(value) { field = value; invalidate() }
    fun submit(state: InstrumentNavigationState, mapBitmap: Bitmap? = null) {
        // Call on the UI thread. Bitmap must remain valid until replaced.
        snapshot = state; map = mapBitmap; invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        snapshot?.let { state ->
            renderer.draw(canvas, width, height, state, map)
            if (showSafeArea && state.previewOnly) {
                val d = state.profile.display
                val output = min(width.toFloat() / d.widthPx, height.toFloat() / d.heightPx)
                val scale = min(d.safeHalfWidth / 230.4, d.safeHalfHeight / 230.4).toFloat() * output
                val cx = (width - d.widthPx * output) / 2 + d.centerX.toFloat() * output
                val cy = (height - d.heightPx * output) / 2 + d.centerY.toFloat() * output
                val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN; style = Paint.Style.STROKE; strokeWidth = 1.5f }
                val r = 230.4f * scale
                if (d.shape == InstrumentShape.CIRCULAR) canvas.drawCircle(cx, cy, r, guide)
                else canvas.drawRect(cx-r, cy-r, cx+r, cy+r, guide)
            }
        }
    }
}

/** Not thread safe: use one renderer per rendering thread. No vehicle commands. */
class InstrumentNavigationRenderer {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bounds = Rect()
    private fun color(s: String) = Color.parseColor(s)
    private fun fill(c: Int) { p.color = c; p.style = Paint.Style.FILL; p.strokeWidth = 1f }
    private fun text(c: Canvas, value: String, x: Float, y: Float, size: Float, ink: Int,
                     maxWidth: Float = 180f, bold: Boolean = false) {
        fill(ink); p.textSize = size; p.textAlign = Paint.Align.CENTER
        p.typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
        var s = value.replace(Regex("[\\p{Cntrl}]"), " ").take(256)
        if (p.measureText(s) > maxWidth) {
            while (s.isNotEmpty() && p.measureText(s + "…") > maxWidth) s = s.dropLast(1)
            s += "…"
        }
        c.drawText(s, x, y, p)
    }
    private fun line(c: Canvas, x: Float, y: Float, xx: Float, yy: Float, ink: Int, w: Float = 2f) {
        fill(ink); p.strokeWidth = w; p.strokeCap = Paint.Cap.ROUND; c.drawLine(x,y,xx,yy,p)
    }
    private fun box(c: Canvas, l: Float,t: Float,r: Float,b: Float,ink: Int) {
        fill(ink); c.drawRoundRect(l,t,r,b,8f,8f,p)
    }
    private fun distance(m: Double?) = if (m == null || !m.isFinite() || m < 0) "—" else if (m >= 1000) String.format(Locale.US,"%.1f km",m/1000) else "${m.roundToInt()} m"
    private fun clock(ms: Long?) = ms?.let { SimpleDateFormat("HH:mm",Locale.US).format(Date(it)) } ?: "—"
    private fun arrow(c: Canvas, type: Int, x: Float,y: Float,ink: Int, scale: Float = 1f) {
        c.save(); c.translate(x,y); c.scale(scale,scale)
        val path = Path()
        when(type) {
            9,10,11 -> { path.moveTo(0f,19f); path.lineTo(0f,-8f); path.lineTo(18f,-8f); path.moveTo(9f,-17f); path.lineTo(18f,-8f); path.lineTo(9f,1f) }
            14,15,16 -> { path.moveTo(0f,19f); path.lineTo(0f,-8f); path.lineTo(-18f,-8f); path.moveTo(-9f,-17f); path.lineTo(-18f,-8f); path.lineTo(-9f,1f) }
            8 -> { path.moveTo(0f,19f); path.lineTo(0f,-18f); path.moveTo(-10f,-8f); path.lineTo(0f,-18f); path.lineTo(10f,-8f) }
            else -> { text(c,"•",0f,9f,28f,ink,40f); c.restore(); return }
        }
        fill(ink); p.style=Paint.Style.STROKE; p.strokeWidth=5f; p.strokeJoin=Paint.Join.ROUND; p.strokeCap=Paint.Cap.ROUND; c.drawPath(path,p); p.style=Paint.Style.FILL; c.restore()
    }
    fun draw(c: Canvas, width: Int, height: Int, s: InstrumentNavigationState, map: Bitmap? = null) {
        if(width<=0 || height<=0) return
        val d=s.profile.display
        val bg=color(if(s.night) "#111719" else "#F5F2E8")
        val fg=color(if(s.night) "#F3EFE5" else "#222925")
        val muted=color(if(s.night) "#A5AFAC" else "#58635E")
        val gold=color(if(s.night) "#D8B57B" else "#926329")
        val red=color(if(s.night) "#FF796B" else "#B52E26")
        fill(Color.BLACK); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        val outputScale=min(width.toFloat()/d.widthPx,height.toFloat()/d.heightPx)
        val scale=min(d.safeHalfWidth/230.4,d.safeHalfHeight/230.4).toFloat()*outputScale
        c.save(); c.translate((width-d.widthPx*outputScale)/2+d.centerX.toFloat()*outputScale,(height-d.heightPx*outputScale)/2+d.centerY.toFloat()*outputScale); c.scale(scale,scale); c.translate(-272f,-256f)
        val clip=Path(); if(d.shape==InstrumentShape.CIRCULAR) clip.addCircle(272f,256f,230.4f,Path.Direction.CW) else clip.addRect(41.6f,25.6f,502.4f,486.4f,Path.Direction.CW)
        c.clipPath(clip); fill(bg); c.drawRect(0f, 0f, 544f, 512f, p)
        val v=s.vehicle
        val compatible=v.profileId==s.profile.id && v.mode==s.mode && !(s.mode==TelemetryMode.REAL && s.profile.previewOnly)
        fun <T> read(r: TelemetryReading<T>): T? = if(compatible && r.quality==TelemetryQuality.VALID) r.value else null
        val rpm=read(v.rpm); val tach=s.profile.tachometer; val max=tach.maxRpm
        if(max!=null) {
            val ticks=tach.majorTicks(); val stride=maxOf(1,ceil(ticks.size/11.0).toInt())
            for(i in 0..60) {
                val value=max.toDouble()*i/60; val a=Math.toRadians(205+130.0*i/60)
                val ink=if(tach.redlineRpm?.let{value>=it}==true) red else if(rpm!=null && value<=rpm) gold else muted
                line(c,272+228*cos(a).toFloat(),256+228*sin(a).toFloat(),272+221*cos(a).toFloat(),256+221*sin(a).toFloat(),ink,1.5f)
            }
            val labels=ticks.filterIndexed { i,_ -> i%stride==0 && (i==0 || max-ticks[i]>=max/12.0) }.plus(max).distinct()
            for(t in labels) {
                val a=Math.toRadians(205+130.0*t/max)
                val label=if(t%1000==0) (t/1000).toString() else String.format(Locale.US,"%.1f",t/1000.0)
                text(c,label,272+198*cos(a).toFloat(),260+198*sin(a).toFloat(),11f,if(tach.redlineRpm?.let{t>=it}==true) red else muted,30f)
            }
        }
        text(c,if(max==null) "RPM · SCALE UNKNOWN" else "RPM × 1000",272f,83f,10f,gold,145f)
        text(c,rpm?.toString()?:"—",272f,100f,15f,if(rpm!=null && tach.redlineRpm?.let{rpm>=it}==true) red else fg,100f)
        text(c,read(v.speedKmh)?.let{String.format(Locale.US,"%.0f",it)}?:"—",272f,151f,52f,fg,112f,true)
        text(c,"km/h",272f,166f,11f,muted)
        text(c,"GEAR",153f,131f,10f,muted,50f)
        val gear=read(v.gear)?.label()?:"—"
        text(c,gear,153f,164f,32f,if(gear=="N") color("#29965F") else fg,70f,true)
        val fuel=read(v.fuelPercent); val warning=s.profile.fuel.warning(fuel); val low=warning==VehicleFuelWarning.LOW || warning==VehicleFuelWarning.CRITICAL
        val fc=if(low) red else fg
        fill(fc); p.style=Paint.Style.STROKE; p.strokeWidth=1.7f
        c.drawRoundRect(382f,117f,395f,135f,2f,2f,p); c.drawRect(385f,120f,392f,126f,p)
        val hose=Path(); hose.moveTo(395f,122f); hose.lineTo(399f,122f); hose.lineTo(399f,132f); hose.quadTo(404f,139f,404f,130f); hose.lineTo(404f,121f); hose.lineTo(401f,117f); c.drawPath(hose,p); p.style=Paint.Style.FILL
        // Match gear numeral size and weight; keep the percent unit smaller.
        val fuelNumber = fuel?.let { floor(it).toInt().toString() } ?: "—"
        fill(fc)
        p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        p.textAlign = Paint.Align.LEFT
        p.textSize = 32f
        val numberWidth = p.measureText(fuelNumber)
        p.textSize = 14f
        val unitWidth = p.measureText("%")
        val fuelLeft = 391f - (numberWidth + 2f + unitWidth) / 2f
        p.textSize = 32f
        c.drawText(fuelNumber, fuelLeft, 164f, p)
        p.textSize = 14f
        c.drawText("%", fuelLeft + numberWidth + 2f, 164f, p)
        line(c,136f,172f,170f,172f,gold); line(c,374f,172f,408f,172f,if(low)red else gold)
        val bottom=if(s.expandMap)407f else 383f
        c.save(); c.clipRect(0f,178f,544f,bottom)
        fill(color(if(s.night) "#202D2E" else "#E0E7D9")); c.drawRect(0f,178f,544f,bottom,p)
        // Bitmap integration is preview-only until provenance and freshness are verified.
        if(s.previewOnly && map!=null && !map.isRecycled) { fill(Color.WHITE); c.drawBitmap(map,null,RectF(0f,178f,544f,bottom),p) }
        else text(c,"MAP NOT CONNECTED",272f,315f,14f,muted,220f)
        c.restore()
        val accepted=s.routeSource==(if(s.previewOnly) InstrumentRouteSource.SIMULATION else InstrumentRouteSource.REAL)
        val turn=s.primaryTurn.takeIf{accepted && s.positionReliable && s.guidanceStatus==InstrumentGuidanceStatus.NAVIGATING}
        if(turn!=null) {
            val next=s.nextTurn
            box(c,70f,184f,if(next==null)474f else 345f,252f,bg)
            arrow(c,turn.type,110f,216f,fg)
            text(c,distance(turn.distanceMeters),if(next==null)290f else 240f,218f,30f,fg,180f,true)
            text(c,turn.streetName.ifBlank{turn.instruction},if(next==null)290f else 240f,239f,13f,fg,if(next==null)300f else 180f)
            if(next!=null) { box(c,352f,184f,474f,252f,bg); text(c,"THEN",413f,200f,10f,muted); arrow(c,next.type,378f,225f,fg,.65f); text(c,distance(next.distanceMeters),432f,232f,16f,fg,74f,true) }
        } else {
            val status=if(!accepted) "NAVIGATION UNAVAILABLE" else when(s.guidanceStatus) {
                InstrumentGuidanceStatus.OFF_ROUTE -> "OFF ROUTE"
                InstrumentGuidanceStatus.REROUTING -> "RECALCULATING"
                InstrumentGuidanceStatus.REROUTE_FAILED -> "REROUTE FAILED"
                InstrumentGuidanceStatus.WAITING_GPS -> "GPS SIGNAL LOST"
                InstrumentGuidanceStatus.ARRIVED -> "ARRIVED"
                InstrumentGuidanceStatus.NAVIGATING -> "GUIDANCE UNAVAILABLE"
                else -> "NO ACTIVE NAVIGATION"
            }
            box(c,80f,184f,464f,224f,bg); text(c,status,272f,209f,17f,fg,350f,true)
        }
        if(low) { box(c,365f,263f,477f,286f,red); text(c,if(warning==VehicleFuelWarning.CRITICAL)"REFUEL NOW" else "LOW FUEL",421f,278f,10f,Color.WHITE,106f,true) }
        val alerts=mutableListOf<String>()
        if(read(v.absWarning)==true) alerts.add("ABS")
        if(read(v.engineWarning)==true) alerts.add("ENGINE")
        if(read(v.coolantWarning)==true) alerts.add("TEMP")
        if(read(v.oilPressureWarning)==true) alerts.add("OIL")
        if(read(v.highBeam)==true) alerts.add("HIGH")
        read(v.turnSignals)?.let{if(it.left)alerts.add("←");if(it.right)alerts.add("→")}
        if(alerts.isNotEmpty()) { box(c,110f,290f,434f,312f,bg); text(c,alerts.joinToString(" · "),272f,305f,12f,red,310f,true) }
        if(s.previewOnly) {
            box(c,147f,348f,397f,369f,bg)
            text(c,"SIMULATION · PREVIEW ONLY",272f,362f,11f,gold,245f,true)
            if(map!=null && !map.isRecycled) {
                val credit = "OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors"
                fill(Color.WHITE)
                p.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                p.textAlign = Paint.Align.CENTER
                p.textSize = 9f
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2.5f
                p.color = Color.BLACK
                c.drawText(credit,272f,bottom-4f,p)
                p.style = Paint.Style.FILL
                p.color = Color.WHITE
                c.drawText(credit,272f,bottom-4f,p)
            }
        }
        val reliable=accepted && s.positionReliable && s.guidanceStatus==InstrumentGuidanceStatus.NAVIGATING
        val remaining=if(reliable)distance(s.remainingDistanceMeters) else if(accepted && s.guidanceStatus==InstrumentGuidanceStatus.ARRIVED)"0 m" else "—"
        text(c,"$remaining · ETA ${clock(s.etaMillis.takeIf{reliable})}",272f,bottom+23,15f,muted,220f)
        s.media?.let{ text(c,"♫ ${it.title} ${if(it.playback==InstrumentPlayback.PLAYING)"Ⅱ" else "▶"}",272f,434f,14f,fg,220f) }
        text(c,clock(s.clockMillis),272f,465f,17f,fg,120f)
        c.restore()
    }
}

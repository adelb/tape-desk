package com.tape.desk.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tape.desk.core.Fmt
import com.tape.desk.engine.Bar
import com.tape.desk.engine.Indicators
import com.tape.desk.engine.Plan
import com.tape.desk.engine.SessionFrame
import com.tape.desk.engine.Sessions
import com.tape.desk.engine.Trade
import com.tape.desk.ui.theme.Carbon
import kotlin.math.max
import kotlin.math.min

/** A horizontal price line with a right-edge label. */
data class ChartLevel(val price: Double, val label: String, val color: Color, val dashed: Boolean = true)

/**
 * The session as the engine sees it: 5-minute candles across a fixed
 * 9:30–16:00 axis, VWAP with its ±1σ band, the 9/20 EMAs, the opening range,
 * yesterday's close, high and low, the pre-market high and low, and the live
 * plan or trade lines. Touch-and-drag reads any bar.
 */
@Composable
fun SessionChart(
    frame: SessionFrame?,
    forming: Bar?,
    plan: Plan?,
    trade: Trade?,
    lastPrice: Double?,
    extraLevels: List<ChartLevel> = emptyList(),
    height: Dp = 240.dp,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var touchX by remember { mutableStateOf<Float?>(null) }
    val textPx = with(density) { 11.sp.toPx() }
    val bars = remember(frame, forming) {
        val done = frame?.bars ?: emptyList()
        if (forming != null) done + forming else done
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(Carbon.background)
            .pointerInput(bars) {
                detectDragGestures(
                    onDragStart = { touchX = it.x },
                    onDrag = { change, _ -> touchX = change.position.x },
                    onDragEnd = { touchX = null },
                    onDragCancel = { touchX = null }
                )
            }
    ) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            drawSession(frame, bars, forming != null, plan, trade, lastPrice, extraLevels, touchX, textPx)
        }
    }
}

private const val SESSION_MINUTES = 390
private const val SLOTS = SESSION_MINUTES / 5

private fun DrawScope.drawSession(
    frame: SessionFrame?,
    bars: List<Bar>,
    hasForming: Boolean,
    plan: Plan?,
    trade: Trade?,
    lastPrice: Double?,
    extraLevels: List<ChartLevel>,
    touchX: Float?,
    textPx: Float
) {
    val labelGutter = textPx * 5.2f
    val plotW = size.width - labelGutter
    val volumeH = size.height * 0.16f
    val priceH = size.height - volumeH - textPx * 1.8f
    val top = textPx * 0.6f
    val slotW = plotW / SLOTS

    val paint = Paint().asFrameworkPaint().apply {
        isAntiAlias = true
        textSize = textPx
        color = android.graphics.Color.parseColor("#8D8D8D")
    }

    // Time grid: every hour from 10:00 to 15:00, plus the 9:30 and 16:00 edges.
    for (h in 0..6) {
        val minute = 30 + h * 60
        if (minute > SESSION_MINUTES) break
        val x = minute / 5f * slotW
        drawLine(Carbon.borderSubtle00, Offset(x, top), Offset(x, top + priceH + volumeH), 1f)
        if (h < 6) drawContext.canvas.nativeCanvas.drawText("${10 + h}:00", x + 4f, size.height - 4f, paint)
    }
    drawContext.canvas.nativeCanvas.drawText("9:30", 2f, size.height - 4f, paint)

    if (bars.isEmpty() || frame == null) {
        paint.color = android.graphics.Color.parseColor("#6F6F6F")
        drawContext.canvas.nativeCanvas.drawText("No session bars yet", 12f, top + priceH / 2f, paint)
        return
    }

    // Price scale: the session's bars and the trade lines set it. Reference
    // levels join only when they sit near the action; a level far away (a
    // 25% gap's previous close) pins to the chart edge instead of squashing
    // today's candles into a sliver.
    var lo = bars.minOf { it.low }
    var hi = bars.maxOf { it.high }
    fun include(v: Double?) { if (v != null && !v.isNaN() && v > 0) { lo = min(lo, v); hi = max(hi, v) } }
    plan?.let { include(it.stop); include(it.target); include(it.trigger) }
    trade?.let { include(it.stop); include(it.target); include(it.entry) }
    include(lastPrice)
    val reach = max(hi - lo, (hi + lo) / 2.0 * 0.02) * 1.5
    val nearLo = lo - reach; val nearHi = hi + reach
    fun near(v: Double?): Boolean = v != null && !v.isNaN() && v > 0 && v >= nearLo && v <= nearHi
    listOfNotNull(frame.daily.prevClose, frame.daily.prevHigh, frame.daily.prevLow, frame.preHigh, frame.preLow).filter(::near).forEach(::include)
    extraLevels.map { it.price }.filter(::near).forEach(::include)
    val pad = (hi - lo) * 0.06
    lo -= pad; hi += pad
    if (hi <= lo) { hi = lo + 1.0 }
    fun y(p: Double): Float = (top + priceH - ((p - lo) / (hi - lo) * priceH)).toFloat()
    val lanes = LabelLanes(textPx, top + textPx * 1.2f, top + priceH)
    /** Where to draw a reference line: its own price, or the edge it lies beyond — stacked so pinned labels never overlap. */
    var pinnedTop = 0
    var pinnedBottom = 0
    fun yPinned(p: Double): Pair<Float, String> = when {
        p > hi -> { pinnedTop++; top + textPx * 1.3f * pinnedTop to " ▲" }
        p < lo -> { pinnedBottom++; top + priceH - 2f - textPx * 1.3f * (pinnedBottom - 1) to " ▼" }
        else -> y(p) to ""
    }
    fun xOf(bar: Bar): Float = (Sessions.minutesSinceOpen(bar.ts).coerceIn(0, SESSION_MINUTES) / 5f) * slotW

    // Price grid and labels.
    val steps = 4
    for (k in 0..steps) {
        val p = lo + (hi - lo) * k / steps
        val yy = y(p)
        drawLine(Carbon.borderSubtle00, Offset(0f, yy), Offset(plotW, yy), 1f)
        paint.color = android.graphics.Color.parseColor("#8D8D8D")
        drawContext.canvas.nativeCanvas.drawText(Fmt.price(p), plotW + 6f, yy + textPx * 0.35f, paint)
    }

    // Opening range box.
    if (frame.orHigh != null && frame.orLow != null) {
        val x1 = frame.orMinutes / 5f * slotW
        drawRect(Carbon.openingRange, Offset(0f, y(frame.orHigh)), Size(x1, y(frame.orLow) - y(frame.orHigh)))
        drawRect(Carbon.openingRange, Offset(x1, y(frame.orHigh)), Size(plotW - x1, y(frame.orLow) - y(frame.orHigh)))
        drawLevel(y(frame.orHigh), plotW, "OR high", Carbon.textHelper, true, paint, textPx, lanes)
        drawLevel(y(frame.orLow), plotW, "OR low", Carbon.textHelper, true, paint, textPx, lanes)
    }

    // Yesterday's close, high and low, and the pre-market range — pinned to an edge when far away.
    frame.daily.prevHigh?.let { val (yy, mark) = yPinned(it); drawLevel(yy, plotW, "Y-high ${Fmt.price(it)}$mark", Carbon.levelPrev, true, paint, textPx, lanes) }
    frame.daily.prevClose?.let { val (yy, mark) = yPinned(it); drawLevel(yy, plotW, "Prev close ${Fmt.price(it)}$mark", Carbon.levelPrev, true, paint, textPx, lanes) }
    frame.daily.prevLow?.let { val (yy, mark) = yPinned(it); drawLevel(yy, plotW, "Y-low ${Fmt.price(it)}$mark", Carbon.levelPrev, true, paint, textPx, lanes) }
    frame.preHigh?.let { val (yy, mark) = yPinned(it); drawLevel(yy, plotW, "PM high ${Fmt.price(it)}$mark", Carbon.levelPre, true, paint, textPx, lanes) }
    frame.preLow?.let { val (yy, mark) = yPinned(it); drawLevel(yy, plotW, "PM low ${Fmt.price(it)}$mark", Carbon.levelPre, true, paint, textPx, lanes) }
    extraLevels.forEach { val (yy, mark) = yPinned(it.price); drawLevel(yy, plotW, "${it.label} ${Fmt.price(it.price)}$mark", it.color, it.dashed, paint, textPx, lanes) }

    // VWAP band and line (on the same 5-minute bars the engine reads).
    val n = frame.n
    if (n > 0) {
        val band = androidx.compose.ui.graphics.Path()
        var started = false
        for (i in 0 until n) {
            if (frame.vwap[i].isNaN()) continue
            val x = xOf(frame.bars[i]) + slotW / 2f
            val yu = y(frame.bandUpper(i, 1.0))
            if (!started) { band.moveTo(x, yu); started = true } else band.lineTo(x, yu)
        }
        for (i in n - 1 downTo 0) {
            if (frame.vwap[i].isNaN()) continue
            band.lineTo(xOf(frame.bars[i]) + slotW / 2f, y(frame.bandLower(i, 1.0)))
        }
        if (started) { band.close(); drawPath(band, Carbon.vwapBand) }
        drawSeries(frame, frame.vwap, Carbon.vwap, 2f, ::y, ::xOf, slotW)
        drawSeries(frame, frame.ema9, Carbon.ema9, 1.5f, ::y, ::xOf, slotW)
        drawSeries(frame, frame.ema20, Carbon.ema20, 1.5f, ::y, ::xOf, slotW)
    }

    // Volume.
    val maxVol = bars.maxOf { it.volume }.coerceAtLeast(1L).toDouble()
    val volTop = top + priceH
    for (b in bars) {
        val x = xOf(b)
        val h = (b.volume / maxVol * volumeH).toFloat()
        drawRect(Carbon.volume, Offset(x + slotW * 0.15f, volTop + volumeH - h), Size(slotW * 0.7f, h))
    }

    // Candles.
    val bodyW = max(2f, slotW * 0.62f)
    bars.forEachIndexed { i, b ->
        val x = xOf(b) + slotW / 2f
        val up = b.close >= b.open
        val color = if (up) Carbon.candleUp else Carbon.candleDown
        val forming = hasForming && i == bars.lastIndex
        drawLine(color, Offset(x, y(b.high)), Offset(x, y(b.low)), 1f)
        val yo = y(b.open); val yc = y(b.close)
        val h = max(1f, kotlin.math.abs(yc - yo))
        if (forming) drawRect(color, Offset(x - bodyW / 2f, min(yo, yc)), Size(bodyW, h), style = Stroke(1.5f))
        else drawRect(color, Offset(x - bodyW / 2f, min(yo, yc)), Size(bodyW, h))
    }

    // Plan or trade lines.
    if (trade != null) {
        drawLevel(y(trade.entry), plotW, "Entry ${Fmt.price(trade.entry)}", Carbon.entry, false, paint, textPx, lanes)
        drawLevel(y(trade.stop), plotW, "Stop ${Fmt.price(trade.stop)}", Carbon.stop, false, paint, textPx, lanes)
        drawLevel(y(trade.target), plotW, "Target ${Fmt.price(trade.target)}", Carbon.target, false, paint, textPx, lanes)
    } else if (plan != null) {
        drawLevel(y(plan.trigger), plotW, "Buy ${Fmt.price(plan.trigger)}", Carbon.entry, false, paint, textPx, lanes)
        drawLevel(y(plan.stop), plotW, "Stop ${Fmt.price(plan.stop)}", Carbon.stop, false, paint, textPx, lanes)
        drawLevel(y(plan.target), plotW, "Target ${Fmt.price(plan.target)}", Carbon.target, false, paint, textPx, lanes)
    }

    // Last print marker on the right edge.
    if (lastPrice != null && !lastPrice.isNaN()) {
        val yy = y(lastPrice)
        drawLine(Carbon.textPrimary, Offset(0f, yy), Offset(plotW, yy), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 6f)))
        drawRect(Carbon.layer03, Offset(plotW, yy - textPx * 0.8f), Size(labelGutter, textPx * 1.5f))
        paint.color = android.graphics.Color.parseColor("#F4F4F4")
        drawContext.canvas.nativeCanvas.drawText(Fmt.price(lastPrice), plotW + 6f, yy + textPx * 0.35f, paint)
    }

    // Crosshair readout.
    if (touchX != null && touchX in 0f..plotW) {
        val slot = (touchX / slotW).toInt().coerceIn(0, SLOTS - 1)
        val bar = bars.firstOrNull { Sessions.minutesSinceOpen(it.ts) / 5 == slot } ?: return
        val x = xOf(bar) + slotW / 2f
        drawLine(Carbon.crosshair, Offset(x, top), Offset(x, top + priceH + volumeH), 1f)
        val idx = frame.bars.indexOf(bar)
        val v = if (idx >= 0 && !frame.vwap[idx].isNaN()) "  VWAP ${Fmt.price(frame.vwap[idx])}" else ""
        val text = "${Fmt.timeNy(bar.ts)}  O ${Fmt.price(bar.open)}  H ${Fmt.price(bar.high)}  L ${Fmt.price(bar.low)}  C ${Fmt.price(bar.close)}  V ${Fmt.volume(bar.volume)}$v"
        val w = paint.measureText(text) + 16f
        val bx = if (x + w + 8f > plotW) max(0f, x - w - 8f) else x + 8f
        drawRect(Carbon.layer02, Offset(bx, top), Size(w, textPx * 1.8f))
        paint.color = android.graphics.Color.parseColor("#F4F4F4")
        drawContext.canvas.nativeCanvas.drawText(text, bx + 8f, top + textPx * 1.25f, paint)
    }
}

private fun DrawScope.drawSeries(
    frame: SessionFrame, series: DoubleArray, color: Color, width: Float,
    y: (Double) -> Float, xOf: (Bar) -> Float, slotW: Float
) {
    var prev: Offset? = null
    for (i in 0 until frame.n) {
        val v = series[i]
        if (v.isNaN()) { prev = null; continue }
        val p = Offset(xOf(frame.bars[i]) + slotW / 2f, y(v))
        if (prev != null) drawLine(color, prev, p, width)
        prev = p
    }
}

private fun DrawScope.drawLevel(
    yy: Float, plotW: Float, label: String, color: Color, dashed: Boolean,
    paint: android.graphics.Paint, textPx: Float, lanes: LabelLanes? = null
) {
    if (yy.isNaN()) return
    drawLine(
        color, Offset(0f, yy), Offset(plotW, yy), 1f,
        pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 4f)) else null
    )
    paint.color = android.graphics.Color.argb(
        255, (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt()
    )
    val w = paint.measureText(label)
    val ly = lanes?.place(yy) ?: yy
    drawRect(Carbon.background, Offset(plotW - w - 8f, ly - textPx * 1.15f), Size(w + 6f, textPx * 1.2f))
    drawContext.canvas.nativeCanvas.drawText(label, plotW - w - 5f, ly - textPx * 0.25f, paint)
}
/**
 * Keeps level labels from overprinting when two levels sit a few cents
 * apart: a label takes its own line's height when free, else the nearest
 * free lane below it, then above, so the line always stays at its price
 * and only the label steps aside.
 */
internal class LabelLanes(private val textPx: Float, private val minY: Float, private val maxY: Float) {
    private val used = ArrayList<Float>()
    fun place(y: Float): Float {
        val step = textPx * 1.25f
        for (k in 0..12) {
            val candidates = if (k == 0) listOf(y) else listOf(y + k * step, y - k * step)
            for (cand in candidates) {
                if (cand < minY || cand > maxY) continue
                if (used.none { kotlin.math.abs(it - cand) < step }) { used.add(cand); return cand }
            }
        }
        used.add(y)
        return y
    }
}


private val Int.sp: androidx.compose.ui.unit.TextUnit get() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

/** Cumulative-R equity curve for the journal. */
@Composable
fun EquityCurve(points: List<Double>, height: Dp = 120.dp, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val textPx = with(density) { 11.sp.toPx() }
    Canvas(modifier.fillMaxWidth().height(height).background(Carbon.layer01)) {
        val paint = Paint().asFrameworkPaint().apply { isAntiAlias = true; textSize = textPx; color = android.graphics.Color.parseColor("#8D8D8D") }
        if (points.size < 2) {
            drawContext.canvas.nativeCanvas.drawText("Needs two closed trades", 12f, size.height / 2f, paint)
            return@Canvas
        }
        val gutter = textPx * 4.5f
        val w = size.width - gutter
        val lo = min(0.0, points.min()); val hi = max(0.0, points.max())
        val span = if (hi - lo <= 0.0) 1.0 else hi - lo
        fun y(v: Double) = (size.height - 12f - ((v - lo) / span * (size.height - 24f))).toFloat()
        val zero = y(0.0)
        drawLine(Carbon.borderStrong, Offset(0f, zero), Offset(w, zero), 1f)
        drawContext.canvas.nativeCanvas.drawText("0R", w + 6f, zero + textPx * 0.35f, paint)
        drawContext.canvas.nativeCanvas.drawText(Fmt.r(hi, 1), w + 6f, y(hi) + textPx * 0.35f, paint)
        if (lo < 0.0) drawContext.canvas.nativeCanvas.drawText(Fmt.r(lo, 1), w + 6f, y(lo) + textPx * 0.35f, paint)
        var prev: Offset? = null
        points.forEachIndexed { i, v ->
            val p = Offset(i.toFloat() / (points.size - 1) * w, y(v))
            if (prev != null) drawLine(if (v >= 0) Carbon.success else Carbon.error, prev!!, p, 2f)
            prev = p
        }
    }
}

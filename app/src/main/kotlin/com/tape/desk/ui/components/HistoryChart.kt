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
import com.tape.desk.ui.theme.Carbon
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One overlay line drawn over the candles; values are index-aligned with the bars, NaN = gap. */
class ChartSeries(val values: DoubleArray, val color: Color, val width: Float = 1.5f, val label: String = "")

/**
 * Candles on a sequential axis: one slot per bar, so it serves both the
 * last five sessions' 5-minute bars and thirty daily bars. Same visual
 * grammar as SessionChart: Carbon ground, 1px rules, mono labels, a 16%
 * volume pane, reference levels pinned to the edge when out of scale,
 * touch-and-drag crosshair with a readout line.
 */
@Composable
fun CandleChart(
    bars: List<Bar>,
    series: List<ChartSeries> = emptyList(),
    levels: List<ChartLevel> = emptyList(),
    /** Indices of bars that begin a new session — a vertical rule is drawn before each. */
    separators: List<Int> = emptyList(),
    /** Bar index -> label drawn under the axis at that bar. */
    xLabels: List<Pair<Int, String>> = emptyList(),
    /** The last bar is still forming: drawn hollow like SessionChart's forming bar. */
    formingLast: Boolean = false,
    lastPrice: Double? = null,
    /** Index-aligned reference volume (e.g. the 20-session average) drawn as a line over the volume pane; NaN = gap. */
    volumeReference: DoubleArray? = null,
    /** The crosshair readout for bar i (the caller formats dates/times). */
    readout: (Int) -> String,
    emptyText: String = "No bars yet",
    height: Dp = 240.dp,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var touchX by remember { mutableStateOf<Float?>(null) }
    val textPx = with(density) { 11.sp.toPx() }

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
            drawCandles(
                bars, series, levels, separators, xLabels, formingLast, lastPrice,
                volumeReference, readout, emptyText, touchX, textPx
            )
        }
    }
}

private fun DrawScope.drawCandles(
    bars: List<Bar>,
    series: List<ChartSeries>,
    levels: List<ChartLevel>,
    separators: List<Int>,
    xLabels: List<Pair<Int, String>>,
    formingLast: Boolean,
    lastPrice: Double?,
    volumeReference: DoubleArray?,
    readout: (Int) -> String,
    emptyText: String,
    touchX: Float?,
    textPx: Float
) {
    val labelGutter = textPx * 5.2f
    val plotW = size.width - labelGutter
    val volumeH = size.height * 0.16f
    val priceH = size.height - volumeH - textPx * 1.8f
    val top = textPx * 0.6f

    val paint = Paint().asFrameworkPaint().apply {
        isAntiAlias = true
        textSize = textPx
        color = android.graphics.Color.parseColor("#8D8D8D")
    }

    if (bars.isEmpty()) {
        paint.color = android.graphics.Color.parseColor("#6F6F6F")
        drawContext.canvas.nativeCanvas.drawText(emptyText, 12f, top + priceH / 2f, paint)
        return
    }

    val slots = bars.size
    val slotW = plotW / slots
    fun xOf(i: Int): Float = i * slotW

    // Price scale: the bars, the overlay series and the last print set it.
    // Reference levels join only when they sit near the action; a far-away
    // level pins to the chart edge instead of squashing the candles.
    var lo = bars.minOf { it.low }
    var hi = bars.maxOf { it.high }
    fun include(v: Double?) { if (v != null && !v.isNaN() && v > 0) { lo = min(lo, v); hi = max(hi, v) } }
    for (s in series) {
        val n = min(s.values.size, slots)
        for (i in 0 until n) include(s.values[i])
    }
    include(lastPrice)
    val reach = max(hi - lo, (hi + lo) / 2.0 * 0.02) * 1.5
    val nearLo = lo - reach; val nearHi = hi + reach
    fun near(v: Double?): Boolean = v != null && !v.isNaN() && v > 0 && v >= nearLo && v <= nearHi
    levels.map { it.price }.filter(::near).forEach(::include)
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

    // Session separators across both panes.
    for (i in separators) {
        if (i <= 0 || i >= slots) continue
        val x = xOf(i)
        drawLine(Carbon.daySeparator, Offset(x, top), Offset(x, top + priceH + volumeH), 1f)
    }

    // Axis labels under the volume pane.
    paint.color = android.graphics.Color.parseColor("#8D8D8D")
    for ((i, label) in xLabels) {
        if (i < 0 || i >= slots) continue
        drawContext.canvas.nativeCanvas.drawText(label, xOf(i) + 4f, size.height - 4f, paint)
    }

    // Price grid and labels.
    val steps = 4
    for (k in 0..steps) {
        val p = lo + (hi - lo) * k / steps
        val yy = y(p)
        drawLine(Carbon.borderSubtle00, Offset(0f, yy), Offset(plotW, yy), 1f)
        paint.color = android.graphics.Color.parseColor("#8D8D8D")
        drawContext.canvas.nativeCanvas.drawText(Fmt.price(p), plotW + 6f, yy + textPx * 0.35f, paint)
    }

    // Reference levels — pinned to an edge when far away.
    levels.forEach { lv ->
        val (yy, mark) = yPinned(lv.price)
        drawLevelLine(yy, plotW, "${lv.label} ${Fmt.price(lv.price)}$mark", lv.color, lv.dashed, paint, textPx, lanes)
    }

    // Overlay series.
    for (s in series) {
        var prev: Offset? = null
        val n = min(s.values.size, slots)
        for (i in 0 until n) {
            val v = s.values[i]
            if (v.isNaN()) { prev = null; continue }
            val p = Offset(xOf(i) + slotW / 2f, y(v))
            if (prev != null) drawLine(s.color, prev, p, s.width)
            prev = p
        }
    }

    // Volume: bars by direction, the reference line over them on the same axis.
    var maxVol = bars.maxOf { it.volume }.coerceAtLeast(1L).toDouble()
    if (volumeReference != null) {
        val n = min(volumeReference.size, slots)
        for (i in 0 until n) { val v = volumeReference[i]; if (!v.isNaN() && v > maxVol) maxVol = v }
    }
    val volTop = top + priceH
    fun yVol(v: Double): Float = (volTop + volumeH - (v / maxVol * volumeH)).toFloat()
    bars.forEachIndexed { i, b ->
        val x = xOf(i)
        val h = (b.volume / maxVol * volumeH).toFloat()
        val color = if (b.close >= b.open) Carbon.volumeUp else Carbon.volumeDown
        drawRect(color, Offset(x + slotW * 0.15f, volTop + volumeH - h), Size(slotW * 0.7f, h))
    }
    if (volumeReference != null) {
        var prev: Offset? = null
        val n = min(volumeReference.size, slots)
        for (i in 0 until n) {
            val v = volumeReference[i]
            if (v.isNaN() || v < 0.0) { prev = null; continue }
            val p = Offset(xOf(i) + slotW / 2f, yVol(v))
            if (prev != null) drawLine(Carbon.volumeAvg, prev, p, 1f)
            prev = p
        }
    }

    // Candles.
    val bodyW = max(2f, slotW * 0.62f)
    bars.forEachIndexed { i, b ->
        val x = xOf(i) + slotW / 2f
        val up = b.close >= b.open
        val color = if (up) Carbon.candleUp else Carbon.candleDown
        val forming = formingLast && i == bars.lastIndex
        drawLine(color, Offset(x, y(b.high)), Offset(x, y(b.low)), 1f)
        val yo = y(b.open); val yc = y(b.close)
        val h = max(1f, abs(yc - yo))
        if (forming) drawRect(color, Offset(x - bodyW / 2f, min(yo, yc)), Size(bodyW, h), style = Stroke(1.5f))
        else drawRect(color, Offset(x - bodyW / 2f, min(yo, yc)), Size(bodyW, h))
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
        val idx = (touchX / slotW).toInt().coerceIn(0, slots - 1)
        val x = xOf(idx) + slotW / 2f
        drawLine(Carbon.crosshair, Offset(x, top), Offset(x, top + priceH + volumeH), 1f)
        val text = readout(idx)
        val w = paint.measureText(text) + 16f
        val bx = if (x + w + 8f > plotW) max(0f, x - w - 8f) else x + 8f
        drawRect(Carbon.layer02, Offset(bx, top), Size(w, textPx * 1.8f))
        paint.color = android.graphics.Color.parseColor("#F4F4F4")
        drawContext.canvas.nativeCanvas.drawText(text, bx + 8f, top + textPx * 1.25f, paint)
    }
}

private fun DrawScope.drawLevelLine(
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

private val Int.sp: androidx.compose.ui.unit.TextUnit get() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

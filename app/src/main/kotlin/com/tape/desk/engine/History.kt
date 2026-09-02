package com.tape.desk.engine

import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One session of daily history with the figures the desk reads it by.
 * Every figure is NaN when it cannot be measured — a first row has no
 * previous close, so it has no change, gap or range share.
 */
data class SessionRow(val date: LocalDate, val bar: Bar, val prevClose: Double?, val live: Boolean = false) {
    val close: Double get() = bar.close
    val volume: Long get() = bar.volume

    /** Close against the previous close. */
    val changePct: Double get() = prevClose?.takeIf { it > 0.0 }?.let { (bar.close / it - 1.0) * 100.0 } ?: Double.NaN

    /** Open against the previous close. */
    val gapPct: Double get() = prevClose?.takeIf { it > 0.0 }?.let { (bar.open / it - 1.0) * 100.0 } ?: Double.NaN

    /** High-to-low range as a share of the previous close. */
    val rangePct: Double get() = prevClose?.takeIf { it > 0.0 }?.let { (bar.high - bar.low) / it * 100.0 } ?: Double.NaN

    /** Where the close sits in the day's range: 100 = closed on the high. */
    val closePosPct: Double get() = if (bar.high > bar.low) (bar.close - bar.low) / (bar.high - bar.low) * 100.0 else Double.NaN

    val isUp: Boolean get() = if (!changePct.isNaN()) changePct > 0.0 else bar.close > bar.open
    val isDown: Boolean get() = if (!changePct.isNaN()) changePct < 0.0 else bar.close < bar.open
}

/** How the last ten sessions' highs and lows compare with the ten before them. */
enum class Structure(val label: String) {
    HIGHER("higher highs and higher lows"),
    LOWER("lower highs and lower lows"),
    MIXED("mixed highs and lows"),
    UNKNOWN("fewer than 20 sessions")
}

/**
 * The daily backdrop of a name: its last [window] sessions with every figure
 * the desk reads them by, plus the moving averages and ATR built on the
 * whole daily history so the first day of the window already has values.
 *
 * [live] is today's session so far, built from the intraday prints. It
 * replaces Yahoo's own partial daily row for the same date (it is fresher)
 * or is appended when the daily feed has not reached today yet. Every
 * series is causal: value at row i uses rows ≤ i.
 */
class HistoryFrame(
    daily: List<Bar>,
    val window: Int = DEFAULT_WINDOW,
    live: Bar? = null,
    liveDate: LocalDate? = null,
    /** A gap this size or larger counts as a gap-up when follow-through is measured. */
    val gapThresholdPct: Double = 3.0
) {
    companion object {
        const val DEFAULT_WINDOW = 30
        const val SMA_FAST = 10
        const val SMA_SLOW = 20
        const val ATR_PERIOD = 14
        const val VOLUME_SESSIONS = 20
        const val VOLUME_MIN_SESSIONS = 5
        const val STRUCTURE_SESSIONS = 10
        const val SLOPE_SESSIONS = 10
        /** A gap that lands on the threshold to floating-point noise still counts. */
        private const val GAP_EPS = 1e-9

        /**
         * Daily bars built from each session's regular 5-minute prints — the
         * fallback when the daily feed itself is missing. Open, high, low,
         * close and volume of the regular session only.
         */
        fun dailyFromSessions(days: List<Sessions.DayBars>): List<Bar> = days
            .filter { it.regular.isNotEmpty() }
            .map { d ->
                val r = d.regular
                Bar(Sessions.regularStart(d.date), r.first().open, r.maxOf { it.high }, r.minOf { it.low }, r.last().close, r.sumOf { it.volume })
            }

        /** Today's daily bar so far from the session's regular prints; null before the first print. */
        fun liveBar(date: LocalDate, regular: List<Bar>, lastPrice: Double? = null): Bar? {
            if (regular.isEmpty()) return null
            val close = lastPrice?.takeIf { it > 0.0 && !it.isNaN() } ?: regular.last().close
            return Bar(
                Sessions.regularStart(date), regular.first().open,
                maxOf(regular.maxOf { it.high }, close), minOf(regular.minOf { it.low }, close),
                close, regular.sumOf { it.volume }
            )
        }
    }

    /** Every session, oldest first, the live one last when present. */
    val rows: List<SessionRow>
    val sma10: DoubleArray
    val sma20: DoubleArray
    val atr14: DoubleArray
    /** Average volume of the [VOLUME_SESSIONS] sessions BEFORE row i (exclusive); NaN under [VOLUME_MIN_SESSIONS]. */
    val avgVolumeBefore: DoubleArray
    /** Row i's volume against [avgVolumeBefore]. */
    val volumeRatio: DoubleArray

    /** Index of the live row, or -1 when today's bar is not in the frame. */
    val liveIndex: Int
    /** Index of the first row inside the window. */
    val windowStart: Int
    val windowRows: List<SessionRow>

    init {
        val byDate = java.util.TreeMap<LocalDate, Bar>()
        for (b in daily) if (b.isValid) byDate[Sessions.dateOf(b.ts)] = b
        var liveIdx = -1
        if (live != null && liveDate != null && live.isValid) {
            byDate[liveDate] = live
            liveIdx = byDate.headMap(liveDate).size
        }
        val out = ArrayList<SessionRow>(byDate.size)
        var prev: Double? = null
        for ((d, b) in byDate) {
            out.add(SessionRow(d, b, prev, live = out.size == liveIdx))
            prev = b.close
        }
        rows = out
        liveIndex = liveIdx
        val bars = rows.map { it.bar }
        val closes = DoubleArray(rows.size) { rows[it].close }
        sma10 = Indicators.sma(closes, SMA_FAST)
        sma20 = Indicators.sma(closes, SMA_SLOW)
        atr14 = Indicators.atr(bars, ATR_PERIOD)
        avgVolumeBefore = DoubleArray(rows.size) { i ->
            val from = maxOf(0, i - VOLUME_SESSIONS)
            if (i - from < VOLUME_MIN_SESSIONS) Double.NaN
            else { var s = 0.0; for (k in from until i) s += rows[k].volume.toDouble(); s / (i - from) }
        }
        volumeRatio = DoubleArray(rows.size) { i ->
            val a = avgVolumeBefore[i]
            if (a.isNaN() || a <= 0.0) Double.NaN else rows[i].volume / a
        }
        windowStart = maxOf(0, rows.size - window)
        windowRows = rows.subList(windowStart, rows.size)
    }

    val isEmpty: Boolean get() = rows.isEmpty()
    val sessions: Int get() = windowRows.size
    val last: SessionRow? get() = rows.lastOrNull()
    val lastIndex: Int get() = rows.lastIndex
    val hasLive: Boolean get() = liveIndex >= 0
    val from: LocalDate? get() = windowRows.firstOrNull()?.date
    val to: LocalDate? get() = windowRows.lastOrNull()?.date

    /** Sessions that have closed — the live one excluded. */
    private val completed: List<SessionRow> get() = if (hasLive) rows.subList(0, rows.size - 1) else rows

    /** Last close against the close before the window; NaN when the window starts at the first row. */
    val returnPct: Double get() {
        val l = last ?: return Double.NaN
        val base = windowRows.first().prevClose ?: return Double.NaN
        return if (base > 0.0) (l.close / base - 1.0) * 100.0 else Double.NaN
    }

    val high: Double get() = windowRows.maxOfOrNull { it.bar.high } ?: Double.NaN
    val highDate: LocalDate? get() = windowRows.maxByOrNull { it.bar.high }?.date
    val low: Double get() = windowRows.minOfOrNull { it.bar.low } ?: Double.NaN
    val lowDate: LocalDate? get() = windowRows.minByOrNull { it.bar.low }?.date

    /** Distance of the last close from the window's high (≤ 0) and low (≥ 0). */
    val fromHighPct: Double get() = last?.let { l -> if (high > 0.0) (l.close / high - 1.0) * 100.0 else Double.NaN } ?: Double.NaN
    val fromLowPct: Double get() = last?.let { l -> if (low > 0.0) (l.close / low - 1.0) * 100.0 else Double.NaN } ?: Double.NaN

    val upDays: Int get() = windowRows.count { it.isUp }
    val downDays: Int get() = windowRows.count { it.isDown }
    val bestDay: SessionRow? get() = windowRows.filter { !it.changePct.isNaN() }.maxByOrNull { it.changePct }
    val worstDay: SessionRow? get() = windowRows.filter { !it.changePct.isNaN() }.minByOrNull { it.changePct }

    val avgRangePct: Double get() = windowRows.map { it.rangePct }.filter { !it.isNaN() }.let { if (it.isEmpty()) Double.NaN else it.average() }

    /** Sample standard deviation of the daily change over the window. */
    val stdevPct: Double get() {
        val xs = windowRows.map { it.changePct }.filter { !it.isNaN() }
        if (xs.size < 2) return Double.NaN
        val m = xs.average()
        return sqrt(xs.sumOf { (it - m) * (it - m) } / (xs.size - 1))
    }

    /** Consecutive sessions in the same direction, counted back from the last row: +3 = three up days, −2 = two down days. */
    val streak: Int get() {
        var n = 0
        var dir = 0
        for (i in rows.indices.reversed()) {
            val r = rows[i]
            val d = when { r.isUp -> 1; r.isDown -> -1; else -> 0 }
            if (d == 0) break
            if (dir == 0) dir = d
            if (d != dir) break
            n++
        }
        return n * dir
    }

    val dailyAtr: Double get() = if (rows.isEmpty()) Double.NaN else atr14[lastIndex]
    val atrPct: Double get() = last?.let { l -> if (l.close > 0.0 && !dailyAtr.isNaN()) dailyAtr / l.close * 100.0 else Double.NaN } ?: Double.NaN

    /** Average volume of the last completed sessions — the baseline a normal day trades. */
    val avgVolume20: Double get() = completed.takeLast(VOLUME_SESSIONS).let { if (it.size < VOLUME_MIN_SESSIONS) Double.NaN else it.map { r -> r.volume.toDouble() }.average() }
    val avgVolume5: Double get() = completed.takeLast(5).let { if (it.size < 5) Double.NaN else it.map { r -> r.volume.toDouble() }.average() }
    /** Recent volume against the baseline: above 1 the name is drawing more trade than usual. */
    val volumeTrend: Double get() = if (avgVolume20 > 0.0 && !avgVolume5.isNaN()) avgVolume5 / avgVolume20 else Double.NaN
    /** Today's volume so far against the baseline; NaN without a live row. */
    val liveVolumeRatio: Double get() = if (!hasLive || avgVolume20.isNaN() || avgVolume20 <= 0.0) Double.NaN else rows[liveIndex].volume / avgVolume20

    val sma20Now: Double get() = if (rows.isEmpty()) Double.NaN else sma20[lastIndex]
    val sma10Now: Double get() = if (rows.isEmpty()) Double.NaN else sma10[lastIndex]
    /** The 20-session average now against [SLOPE_SESSIONS] sessions ago, in percent. */
    val sma20SlopePct: Double get() {
        val i = lastIndex - SLOPE_SESSIONS
        if (i < 0) return Double.NaN
        val back = sma20[i]
        return if (back.isNaN() || back <= 0.0 || sma20Now.isNaN()) Double.NaN else (sma20Now / back - 1.0) * 100.0
    }
    val closeVsSma20Pct: Double get() = last?.let { l -> if (sma20Now > 0.0) (l.close / sma20Now - 1.0) * 100.0 else Double.NaN } ?: Double.NaN
    val closeVsSma10Pct: Double get() = last?.let { l -> if (sma10Now > 0.0) (l.close / sma10Now - 1.0) * 100.0 else Double.NaN } ?: Double.NaN

    val structure: Structure get() {
        val n = STRUCTURE_SESSIONS
        if (rows.size < 2 * n) return Structure.UNKNOWN
        val recent = rows.subList(rows.size - n, rows.size)
        val before = rows.subList(rows.size - 2 * n, rows.size - n)
        val hh = recent.maxOf { it.bar.high } > before.maxOf { it.bar.high }
        val hl = recent.minOf { it.bar.low } > before.minOf { it.bar.low }
        val lh = recent.maxOf { it.bar.high } < before.maxOf { it.bar.high }
        val ll = recent.minOf { it.bar.low } < before.minOf { it.bar.low }
        return when {
            hh && hl -> Structure.HIGHER
            lh && ll -> Structure.LOWER
            else -> Structure.MIXED
        }
    }

    /** Sessions in the window that opened [gapThresholdPct] or more over the previous close. */
    val gapUps: List<SessionRow> get() = windowRows.filter { !it.gapPct.isNaN() && it.gapPct >= gapThresholdPct - GAP_EPS }
    /** Of those, the ones that closed over their open — the gap held. */
    val gapUpsHeld: Int get() = gapUps.count { it.bar.close > it.bar.open }
    val gapFollowThroughPct: Double get() = gapUps.size.let { if (it == 0) Double.NaN else gapUpsHeld * 100.0 / it }
}

/** Which way the daily backdrop leans for an intraday long. */
enum class Backdrop(val label: String) {
    TAILWIND("Tailwind"),
    NEUTRAL("Neutral"),
    HEADWIND("Headwind"),
    NO_READ("No read")
}

/** The angles the backdrop is read from, in the order they are shown. */
enum class HistoryLens(val label: String) {
    TREND("Trend"),
    MOMENTUM("Momentum"),
    POSITION("Position"),
    STRUCTURE("Structure"),
    VOLATILITY("Volatility"),
    VOLUME("Volume"),
    GAPS("Gaps"),
    RELATIVE("Relative")
}

data class HistoryFinding(val lens: HistoryLens, val tone: Tone, val text: String, val short: String)

/**
 * The read of a name's last thirty sessions: every measured fact, tallied
 * into a backdrop, with the figures the summary strip shows. Rebuilt from
 * the daily bars every poll; nothing is remembered between polls.
 */
data class HistoryRead(
    val backdrop: Backdrop,
    val forVotes: Int,
    val againstVotes: Int,
    val findings: List<HistoryFinding>,
    val summary: String,
    val sessions: Int,
    val from: LocalDate?,
    val to: LocalDate?,
    val returnPct: Double,
    val benchmarkName: String,
    val benchmarkReturnPct: Double,
    val relativePct: Double,
    val basis: String
) {
    val score: Int get() = forVotes - againstVotes
}

/**
 * Reads the daily backdrop the way the live [Analyst] reads the session:
 * measured facts with their numbers in the text, thresholds in the open,
 * a missing series a note and never a vote.
 */
object HistoryAnalyst {
    /** A window return this size either way reads as momentum. */
    const val MOMENTUM_PCT = 5.0
    /** Within this of the window's high or low reads as pressing it. */
    const val NEAR_EXTREME_PCT = 3.0
    /** An average daily range under this cannot pay the desk's targets inside a day. */
    const val QUIET_RANGE_PCT = 1.5
    /** Recent volume this far over or under the baseline reads as expanding or drying up. */
    const val VOLUME_EXPANDING = 1.3
    const val VOLUME_DRYING = 0.7
    /** Gap-ups held this often read as a name that follows through. */
    const val FOLLOW_THROUGH_PCT = 60.0
    const val FADE_PCT = 40.0
    /** Outperformance of the benchmark over the window that counts. */
    const val RELATIVE_PCT = 5.0
    /** Votes one side must lead by before the backdrop leaves neutral. */
    const val BACKDROP_THRESHOLD = 2
    /** Fewer sessions than this and the read is refused. */
    const val MIN_SESSIONS = 5

    fun read(h: HistoryFrame?, benchmarkReturnPct: Double? = null, benchmarkName: String = "SPY"): HistoryRead? {
        if (h == null || h.sessions < MIN_SESSIONS) return null
        val last = h.last ?: return null
        val out = ArrayList<HistoryFinding>()
        val w = h.sessions

        // Trend: the close against the 20-session average, and which way the average points.
        val vs20 = h.closeVsSma20Pct
        val slope = h.sma20SlopePct
        if (!vs20.isNaN() && !h.sma20Now.isNaN()) {
            val over = vs20 > 0.0
            val rising = !slope.isNaN() && slope > 0.0
            val falling = !slope.isNaN() && slope < 0.0
            val dir = when { slope.isNaN() -> ""; rising -> "rising "; falling -> "falling "; else -> "flat " }
            val text = "Close ${Num.pct(abs(vs20))} ${if (over) "over" else "under"} the ${dir}20-session average ${Num.price(h.sma20Now)}" +
                (if (!slope.isNaN()) " (${Num.signedPct(slope)} over $SLOPE sessions)" else "") +
                (if (!h.sma10Now.isNaN()) " · 10-session ${Num.price(h.sma10Now)}" else "")
            val tone = when {
                over && rising -> Tone.FOR
                !over && falling -> Tone.AGAINST
                else -> Tone.NOTE
            }
            val short = when (tone) {
                Tone.FOR -> "over a rising 20-day"
                Tone.AGAINST -> "under a falling 20-day"
                else -> "${if (over) "over" else "under"} a ${dir.trim().ifEmpty { "" }} 20-day".replace("  ", " ")
            }
            out.add(HistoryFinding(HistoryLens.TREND, tone, text, short))
        } else {
            out.add(HistoryFinding(HistoryLens.TREND, Tone.NOTE, "20-session average needs ${HistoryFrame.SMA_SLOW} sessions — ${h.rows.size} on hand", "average warming up"))
        }

        // Momentum: the window's return, the up/down split and the current streak.
        val ret = h.returnPct
        val streak = h.streak
        val streakText = when {
            streak > 1 -> " · $streak-day up streak"
            streak < -1 -> " · ${-streak}-day down streak"
            else -> ""
        }
        if (!ret.isNaN()) {
            val tone = when { ret >= MOMENTUM_PCT -> Tone.FOR; ret <= -MOMENTUM_PCT -> Tone.AGAINST; else -> Tone.NOTE }
            out.add(HistoryFinding(
                HistoryLens.MOMENTUM, tone,
                "${Num.signedPct(ret)} over $w sessions · ${h.upDays} up, ${h.downDays} down$streakText",
                when (tone) { Tone.FOR -> "${Num.signedPct(ret)} in $w sessions"; Tone.AGAINST -> "${Num.signedPct(ret)} in $w sessions"; else -> "flat over $w sessions" }
            ))
        } else {
            out.add(HistoryFinding(HistoryLens.MOMENTUM, Tone.NOTE, "${h.upDays} up, ${h.downDays} down$streakText · no close before the window to measure the return", "no window return"))
        }

        // Position: where the print sits between the window's high and low.
        val fh = h.fromHighPct
        val fl = h.fromLowPct
        if (!fh.isNaN() && !fl.isNaN()) {
            val nearHigh = -fh <= NEAR_EXTREME_PCT
            val nearLow = fl <= NEAR_EXTREME_PCT
            val text = "${Num.pct(-fh)} under the $w-session high ${Num.price(h.high)} (${dateText(h.highDate)}) · ${Num.pct(fl)} over the low ${Num.price(h.low)} (${dateText(h.lowDate)})"
            val tone = when { nearHigh && !nearLow -> Tone.FOR; nearLow && !nearHigh -> Tone.AGAINST; else -> Tone.NOTE }
            val short = when (tone) { Tone.FOR -> "at the $w-session high"; Tone.AGAINST -> "at the $w-session low"; else -> "mid-window" }
            out.add(HistoryFinding(HistoryLens.POSITION, tone, text, short))
        }

        // Structure: the last ten sessions' extremes against the ten before.
        val st = h.structure
        val tone = when (st) { Structure.HIGHER -> Tone.FOR; Structure.LOWER -> Tone.AGAINST; else -> Tone.NOTE }
        out.add(HistoryFinding(HistoryLens.STRUCTURE, tone, "${st.label.replaceFirstChar { it.uppercase() }} over the last ${HistoryFrame.STRUCTURE_SESSIONS} sessions against the ${HistoryFrame.STRUCTURE_SESSIONS} before", st.label))

        // Volatility: how much a normal day moves, and whether that pays.
        val atr = h.dailyAtr
        val range = h.avgRangePct
        val sd = h.stdevPct
        if (!range.isNaN() || !atr.isNaN()) {
            val parts = ArrayList<String>()
            if (!atr.isNaN()) parts.add("Daily ATR ${Num.price(atr)}" + (if (!h.atrPct.isNaN()) " (${Num.pct(h.atrPct)})" else ""))
            if (!range.isNaN()) parts.add("average range ${Num.pct(range)}")
            if (!sd.isNaN()) parts.add("daily σ ${Num.pct(sd)}")
            val quiet = !range.isNaN() && range < QUIET_RANGE_PCT
            out.add(HistoryFinding(
                HistoryLens.VOLATILITY, if (quiet) Tone.AGAINST else Tone.NOTE,
                parts.joinToString(" · ") + (if (quiet) " · too quiet to pay a 2R target inside a day" else ""),
                if (quiet) "too quiet" else "range ${Num.pct(range)}"
            ))
        }

        // Volume: the last five sessions against the twenty before, and today's share.
        val vt = h.volumeTrend
        val liveShare = h.liveVolumeRatio
        if (!vt.isNaN()) {
            val t = when { vt >= VOLUME_EXPANDING -> Tone.FOR; vt <= VOLUME_DRYING -> Tone.AGAINST; else -> Tone.NOTE }
            val word = when (t) { Tone.FOR -> "expanding"; Tone.AGAINST -> "drying up"; else -> "normal" }
            val today = if (!liveShare.isNaN()) " · today ${Num.pct(liveShare * 100.0, 0)} of a normal day so far" else ""
            out.add(HistoryFinding(
                HistoryLens.VOLUME, t,
                "5-session volume ${Num.ratio(vt)} the 20-session average ${Num.volume(h.avgVolume20.toLong())} — $word$today",
                "volume $word"
            ))
        } else {
            out.add(HistoryFinding(HistoryLens.VOLUME, Tone.NOTE, "Volume baseline needs ${HistoryFrame.VOLUME_MIN_SESSIONS} completed sessions", "no volume baseline"))
        }

        // Gaps: does this name follow through when it gaps up, or fade?
        val gaps = h.gapUps
        if (gaps.size >= 2) {
            val ft = h.gapFollowThroughPct
            val t = when { ft >= FOLLOW_THROUGH_PCT -> Tone.FOR; ft <= FADE_PCT -> Tone.AGAINST; else -> Tone.NOTE }
            out.add(HistoryFinding(
                HistoryLens.GAPS, t,
                "${h.gapUpsHeld} of ${gaps.size} gap-ups of ${Num.pct(h.gapThresholdPct, 0)} or more closed over their open",
                when (t) { Tone.FOR -> "gaps follow through"; Tone.AGAINST -> "gaps fade"; else -> "gaps split" }
            ))
        } else {
            val text = if (gaps.size == 1) {
                val g = gaps.first()
                "One gap-up of ${Num.pct(h.gapThresholdPct, 0)} or more (${dateText(g.date)}, ${Num.signedPct(g.gapPct)}) — ${if (g.bar.close > g.bar.open) "held" else "faded"} · too few to read"
            } else "No gap-ups of ${Num.pct(h.gapThresholdPct, 0)} or more in $w sessions"
            out.add(HistoryFinding(HistoryLens.GAPS, Tone.NOTE, text, "no gap history"))
        }

        // Relative: the window's return against the benchmark's.
        val bench = benchmarkReturnPct?.takeUnless { it.isNaN() }
        val rel = if (bench != null && !ret.isNaN()) ret - bench else Double.NaN
        if (!rel.isNaN() && bench != null) {
            val t = when { rel >= RELATIVE_PCT -> Tone.FOR; rel <= -RELATIVE_PCT -> Tone.AGAINST; else -> Tone.NOTE }
            out.add(HistoryFinding(
                HistoryLens.RELATIVE, t,
                "${Num.signedPct(rel)} against $benchmarkName's ${Num.signedPct(bench)} over $w sessions",
                when (t) { Tone.FOR -> "leading $benchmarkName"; Tone.AGAINST -> "lagging $benchmarkName"; else -> "in line with $benchmarkName" }
            ))
        } else {
            out.add(HistoryFinding(HistoryLens.RELATIVE, Tone.NOTE, if (bench == null) "No $benchmarkName read to compare against" else "No window return to compare with $benchmarkName", "no $benchmarkName read"))
        }

        val fors = out.count { it.tone == Tone.FOR }
        val against = out.count { it.tone == Tone.AGAINST }
        val backdrop = when {
            fors + against == 0 -> Backdrop.NO_READ
            fors - against >= BACKDROP_THRESHOLD -> Backdrop.TAILWIND
            against - fors >= BACKDROP_THRESHOLD -> Backdrop.HEADWIND
            else -> Backdrop.NEUTRAL
        }
        val summary = if (backdrop == Backdrop.NO_READ) "Not enough measured facts for a read" else buildList {
            val f = out.filter { it.tone == Tone.FOR }.map { it.short }
            val a = out.filter { it.tone == Tone.AGAINST }.map { it.short }
            if (f.isNotEmpty()) add("For: ${f.joinToString(", ")}")
            if (a.isNotEmpty()) add("Against: ${a.joinToString(", ")}")
        }.joinToString(" · ")
        val basis = buildString {
            append("$w daily bars ${dateText(h.from)} – ${dateText(h.to)}")
            if (h.hasLive) append(" · today's bar live from the session's prints") else append(" · last bar is a closed session")
        }
        return HistoryRead(
            backdrop = backdrop, forVotes = fors, againstVotes = against, findings = out, summary = summary,
            sessions = w, from = h.from, to = h.to, returnPct = ret,
            benchmarkName = benchmarkName, benchmarkReturnPct = bench ?: Double.NaN, relativePct = rel,
            basis = basis
        )
    }

    private const val SLOPE = HistoryFrame.SLOPE_SESSIONS

    private val dayFmt = java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.US)
    private fun dateText(d: LocalDate?): String = d?.format(dayFmt) ?: "—"
}

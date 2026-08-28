package com.tape.desk.engine

import java.time.LocalDate

/** What yesterday's daily bar and recent history say about a symbol. */
data class DailyContext(
    val prevDate: LocalDate? = null,
    val prevClose: Double? = null,
    val prevHigh: Double? = null,
    val prevLow: Double? = null,
    /** 20-session average daily volume. */
    val avgDailyVolume: Double? = null,
    /** 14-session daily ATR — the room a normal day gives. */
    val dailyAtr: Double? = null
) {
    val dailyAtrPct: Double? get() = if (dailyAtr != null && prevClose != null && prevClose > 0.0) dailyAtr / prevClose * 100.0 else null
}

/**
 * One session's regular bars with every derived series the setups read.
 * Series are index-aligned with [bars] and causal (value at i uses bars ≤ i).
 * EMA, ATR and RSI are warmed up on [prior] sessions so the first bars of the
 * day have real values, the way a continuous 5-minute chart shows them.
 */
class SessionFrame(
    val date: LocalDate,
    val bars: List<Bar>,
    val pre: List<Bar>,
    val daily: DailyContext,
    val config: DeskConfig,
    prior: List<Bar> = emptyList(),
    val volumeCurve: VolumeCurve? = null,
    val bucketSeconds: Long = Bars.FIVE_MIN
) {
    val n: Int = bars.size

    val vwap: DoubleArray
    val vwapSigma: DoubleArray
    val ema9: DoubleArray
    val ema20: DoubleArray
    val atr: DoubleArray
    val rsi: DoubleArray
    val hod: DoubleArray
    val lod: DoubleArray
    val cumVolume: LongArray

    val open: Double? = bars.firstOrNull()?.open
    val gapPct: Double? = run {
        val o = open; val pc = daily.prevClose
        if (o != null && pc != null && pc > 0.0) (o / pc - 1.0) * 100.0 else null
    }
    val preHigh: Double? = pre.maxOfOrNull { it.high }
    val preLow: Double? = pre.minOfOrNull { it.low }
    val preVolume: Long = pre.sumOf { it.volume }

    val orMinutes: Int = config.openingRangeMinutes
    val orHigh: Double?
    val orLow: Double?
    /** Index of the last bar inside the opening range; -1 while the range is still forming. */
    val orLastIndex: Int

    init {
        val all = prior + bars
        val offset = prior.size
        val closesAll = DoubleArray(all.size) { all[it].close }
        ema9 = Indicators.ema(closesAll, 9).copyOfRange(offset, all.size)
        ema20 = Indicators.ema(closesAll, 20).copyOfRange(offset, all.size)
        atr = Indicators.atr(all, 14).copyOfRange(offset, all.size)
        rsi = Indicators.rsi(closesAll, 14).copyOfRange(offset, all.size)
        val v = Indicators.vwap(bars)
        vwap = v.vwap
        vwapSigma = v.sigma
        hod = Indicators.runningHigh(bars)
        lod = Indicators.runningLow(bars)
        cumVolume = Indicators.cumulativeVolume(bars)

        var lastOr = -1
        for (i in bars.indices) if (minute(i) + barMinutes() <= orMinutes) lastOr = i else break
        val complete = lastOr >= 0 && minute(lastOr) + barMinutes() >= orMinutes
        orLastIndex = if (complete) lastOr else -1
        orHigh = if (complete) bars.subList(0, lastOr + 1).maxOf { it.high } else null
        orLow = if (complete) bars.subList(0, lastOr + 1).minOf { it.low } else null
    }

    private fun barMinutes(): Int = (bucketSeconds / 60L).toInt()

    /** Minutes from the 9:30 open to the START of bar i. */
    fun minute(i: Int): Int = Sessions.minutesSinceOpen(bars[i].ts)

    /** Minutes from the open to the END of bar i. */
    fun endMinute(i: Int): Int = minute(i) + barMinutes()

    fun endTs(i: Int): Long = bars[i].ts + bucketSeconds

    fun orComplete(i: Int): Boolean = orLastIndex in 0..i

    /** Relative volume through the end of bar i; null without a baseline. */
    fun relVolume(i: Int): Double? = volumeCurve?.relativeVolume(cumVolume[i], endMinute(i))

    fun bandUpper(i: Int, k: Double): Double = vwap[i] + k * vwapSigma[i]
    fun bandLower(i: Int, k: Double): Double = vwap[i] - k * vwapSigma[i]

    fun aboveVwap(i: Int): Boolean = !vwap[i].isNaN() && bars[i].close > vwap[i]

    /** Average volume of the [window] bars before i (exclusive); NaN when none. */
    fun avgVolumeBefore(i: Int, window: Int): Double {
        val from = maxOf(0, i - window)
        if (from >= i) return Double.NaN
        var s = 0L
        for (k in from until i) s += bars[k].volume
        return s.toDouble() / (i - from)
    }

    /** The reading of every level at bar i, for the UI. */
    fun levelsAt(i: Int): Levels = Levels(
        last = bars[i].close,
        ts = endTs(i),
        open = open,
        prevClose = daily.prevClose,
        prevHigh = daily.prevHigh,
        prevLow = daily.prevLow,
        preHigh = preHigh,
        preLow = preLow,
        preVolume = preVolume,
        gapPct = gapPct,
        orHigh = if (orComplete(i)) orHigh else null,
        orLow = if (orComplete(i)) orLow else null,
        orMinutes = orMinutes,
        hod = hod[i],
        lod = lod[i],
        vwap = vwap[i].takeUnless { it.isNaN() },
        vwapSigma = vwapSigma[i].takeUnless { it.isNaN() },
        ema9 = ema9[i].takeUnless { it.isNaN() },
        ema20 = ema20[i].takeUnless { it.isNaN() },
        atr = atr[i].takeUnless { it.isNaN() },
        rsi = rsi[i].takeUnless { it.isNaN() },
        cumVolume = cumVolume[i],
        relVolume = relVolume(i),
        avgDailyVolume = daily.avgDailyVolume,
        dailyAtr = daily.dailyAtr
    )
}

/** A snapshot of every level the desk shows, all measured, null when unknown. */
data class Levels(
    val last: Double,
    val ts: Long,
    val open: Double?,
    val prevClose: Double?,
    val prevHigh: Double?,
    val prevLow: Double?,
    val preHigh: Double?,
    val preLow: Double?,
    val preVolume: Long,
    val gapPct: Double?,
    val orHigh: Double?,
    val orLow: Double?,
    val orMinutes: Int,
    val hod: Double,
    val lod: Double,
    val vwap: Double?,
    val vwapSigma: Double?,
    val ema9: Double?,
    val ema20: Double?,
    val atr: Double?,
    val rsi: Double?,
    val cumVolume: Long,
    val relVolume: Double?,
    val avgDailyVolume: Double?,
    val dailyAtr: Double?
) {
    val dayChangePct: Double? get() = prevClose?.takeIf { it > 0.0 }?.let { (last / it - 1.0) * 100.0 }
    val vsVwapPct: Double? get() = vwap?.takeIf { it > 0.0 }?.let { (last / it - 1.0) * 100.0 }
    val rangePosPct: Double? get() = if (hod > lod) (last - lod) / (hod - lod) * 100.0 else null
    val atrPct: Double? get() = atr?.let { it / last * 100.0 }
}

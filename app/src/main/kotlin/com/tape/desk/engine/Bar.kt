package com.tape.desk.engine

/**
 * One price bar. [ts] is the bar's START in epoch seconds; a 1-minute bar
 * covers [ts, ts + 60), a 5-minute bar [ts, ts + 300).
 */
data class Bar(
    val ts: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long
) {
    val typicalPrice: Double get() = (high + low + close) / 3.0
    val isValid: Boolean
        get() = open > 0.0 && high > 0.0 && low > 0.0 && close > 0.0 &&
            high >= low && volume >= 0L &&
            !open.isNaN() && !high.isNaN() && !low.isNaN() && !close.isNaN()
}

object Bars {
    const val FIVE_MIN = 300L
    const val ONE_MIN = 60L

    /**
     * Aggregates finer bars into [bucketSeconds] buckets aligned to the epoch
     * (Yahoo aligns its 5-minute bars the same way: 9:30, 9:35, ...).
     * Input must be sorted by time; invalid bars are dropped.
     */
    fun aggregate(bars: List<Bar>, bucketSeconds: Long = FIVE_MIN): List<Bar> {
        if (bars.isEmpty()) return emptyList()
        val out = ArrayList<Bar>(bars.size / 5 + 1)
        var bucket = -1L
        var o = 0.0; var h = 0.0; var l = 0.0; var c = 0.0; var v = 0L
        for (b in bars) {
            if (!b.isValid) continue
            val key = b.ts - Math.floorMod(b.ts, bucketSeconds)
            if (key != bucket) {
                if (bucket >= 0L) out.add(Bar(bucket, o, h, l, c, v))
                bucket = key; o = b.open; h = b.high; l = b.low; c = b.close; v = b.volume
            } else {
                if (b.high > h) h = b.high
                if (b.low < l) l = b.low
                c = b.close
                v += b.volume
            }
        }
        if (bucket >= 0L) out.add(Bar(bucket, o, h, l, c, v))
        return out
    }

    /**
     * Splits aggregated bars into the ones that have fully closed by [nowTs]
     * and the one still forming (null when the last bucket has closed).
     */
    fun splitForming(bars: List<Bar>, bucketSeconds: Long, nowTs: Long): Pair<List<Bar>, Bar?> {
        if (bars.isEmpty()) return emptyList<Bar>() to null
        val last = bars.last()
        return if (last.ts + bucketSeconds <= nowTs) bars to null
        else bars.dropLast(1) to last
    }
}

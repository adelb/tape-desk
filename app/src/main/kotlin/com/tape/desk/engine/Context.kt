package com.tape.desk.engine

/** The broad tape: is the market helping longs right now? */
enum class Regime(val label: String) {
    RISK_ON("Risk on"),
    MIXED("Mixed"),
    RISK_OFF("Risk off"),
    UNKNOWN("No read")
}

data class IndexRead(
    val symbol: String,
    val last: Double,
    val prevClose: Double,
    val vwap: Double?,
    val asOf: Long
) {
    val dayPct: Double get() = if (prevClose > 0.0) (last / prevClose - 1.0) * 100.0 else Double.NaN
    val aboveVwap: Boolean? get() = vwap?.let { last > it }
}

data class MarketContext(
    val spy: IndexRead?,
    val qqq: IndexRead?,
    val vix: IndexRead?,
    val regime: Regime,
    val facts: List<String>
)

object MarketContextEngine {
    /**
     * Three measured facts vote: SPY above its VWAP, QQQ above its VWAP, VIX
     * below yesterday's close. Two or more for → risk on; two or more against
     * → risk off. Nothing is inferred when a read is missing.
     */
    fun read(spy: IndexRead?, qqq: IndexRead?, vix: IndexRead?): MarketContext {
        val facts = ArrayList<String>()
        var score = 0
        var votes = 0
        fun vote(name: String, above: Boolean?, ref: String) {
            if (above == null) { facts.add("$name: no $ref read"); return }
            votes++
            score += if (above) 1 else -1
            facts.add("$name ${if (above) "above" else "below"} $ref")
        }
        vote("SPY", spy?.aboveVwap, "VWAP")
        vote("QQQ", qqq?.aboveVwap, "VWAP")
        if (vix != null && vix.prevClose > 0.0) {
            val falling = vix.last < vix.prevClose
            votes++
            score += if (falling) 1 else -1
            facts.add("VIX ${Num.price(vix.last)} ${if (falling) "down" else "up"} from ${Num.price(vix.prevClose)}")
        } else facts.add("VIX: no read")
        val regime = when {
            votes == 0 -> Regime.UNKNOWN
            score >= 2 -> Regime.RISK_ON
            score <= -2 -> Regime.RISK_OFF
            else -> Regime.MIXED
        }
        return MarketContext(spy, qqq, vix, regime, facts)
    }

    fun indexRead(symbol: String, regularBars: List<Bar>, last: Double, prevClose: Double, asOf: Long): IndexRead {
        val v = if (regularBars.isEmpty()) null else Indicators.vwap(regularBars).vwap.last().takeUnless { it.isNaN() }
        return IndexRead(symbol, last, prevClose, v, asOf)
    }
}

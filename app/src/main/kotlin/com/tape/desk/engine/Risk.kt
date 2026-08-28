package com.tape.desk.engine

import kotlin.math.floor

/** Position sizing from the risk budget, and the daily rails. */
object Risk {

    data class Sizing(
        val shares: Int,
        val cost: Double,
        val riskDollars: Double,
        val riskPerShare: Double,
        val note: String?
    )

    /**
     * Shares = risk budget ÷ distance to the stop, capped by the maximum
     * position size. Zero shares means the stop is too wide for the budget —
     * the plan is shown, but it cannot be taken at this account size.
     */
    fun size(config: DeskConfig, entry: Double, stop: Double): Sizing {
        val perShare = entry - stop
        if (perShare <= 0.0 || entry <= 0.0) return Sizing(0, 0.0, 0.0, perShare, "Stop is not below entry")
        val budget = config.riskDollars
        var shares = floor(budget / perShare).toInt()
        var note: String? = null
        val cap = config.maxPositionDollars
        if (shares * entry > cap) {
            shares = floor(cap / entry).toInt()
            note = "Capped by max position ${Num.money(cap)}"
        }
        if (shares < 1) {
            return Sizing(0, 0.0, 0.0, perShare, "One share risks ${Num.money(perShare)}, over the ${Num.money(budget)} budget")
        }
        return Sizing(shares, shares * entry, shares * perShare, perShare, note)
    }

    /** R-multiple of a fill: profit per share over initial risk per share. */
    fun r(entry: Double, initialStop: Double, exit: Double): Double {
        val risk = entry - initialStop
        return if (risk <= 0.0) Double.NaN else (exit - entry) / risk
    }

    /** Where the account stands today against its own rules. */
    data class Rails(
        val tradesToday: Int,
        val realizedR: Double,
        val maxTrades: Int,
        val lossLimitR: Double
    ) {
        val tradesLeft: Int get() = maxOf(0, maxTrades - tradesToday)
        val lossLimitHit: Boolean get() = realizedR <= -lossLimitR
        val standAside: Boolean get() = tradesLeft == 0 || lossLimitHit
        val reason: String?
            get() = when {
                lossLimitHit -> "Daily loss limit reached (${Num.r(realizedR)} vs −${Num.r(lossLimitR).drop(1)}) — done for today"
                tradesLeft == 0 -> "$maxTrades of $maxTrades trades taken — done for today"
                else -> null
            }
    }
}

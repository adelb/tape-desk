package com.tape.desk.engine

import java.time.LocalTime

/** The playbook setups the desk can arm. Long side only in this version. */
enum class SetupKind(val label: String, val short: String, val description: String) {
    ORB(
        "Opening range breakout", "ORB",
        "Buy a break above the opening-range high while price holds above VWAP on real volume; stop under the range low."
    ),
    GAP_GO(
        "Gap and go", "GAP",
        "A stock gapping up on volume: buy a break of the first 5-minute high (or the pre-market high if higher) in the first half hour; stop under that first bar."
    ),
    VWAP_RECLAIM(
        "VWAP reclaim", "RCLM",
        "After trading under VWAP, a 5-minute close back above it on rising volume; buy above that bar, stop under the base it reclaimed from."
    ),
    VWAP_PULLBACK(
        "VWAP pullback", "PBK",
        "In an uptrend, a touch of VWAP that closes back above it; buy above that bar, stop under its low."
    ),
    HOD_BREAK(
        "High-of-day break", "HOD",
        "Consolidating within reach of the session high, above VWAP, on elevated volume; buy the break, stop under the last half hour's low."
    ),
    RED_TO_GREEN(
        "Red to green", "R2G",
        "Opened below yesterday's close and now pressing it: buy the cross back above yesterday's close, stop under the base."
    ),
    EMA_PULLBACK(
        "9 EMA pullback", "EMA9",
        "Trending above the 9 and 20 EMAs after a fresh high: buy the bar that touches the 9 EMA and closes above it."
    )
}

enum class TrailStyle(val label: String, val description: String) {
    ATR("ATR trail", "Once +1R, the stop follows the highest close minus 2 × ATR."),
    EMA9("9 EMA trail", "Once +1R, exit on a 5-minute close below the 9 EMA."),
    NONE("No trail", "Stop moves to breakeven at +1R, then only the target or the stop.")
}

/**
 * Every knob the engine reads. Defaults are the widely taught day-trading
 * discipline rails: 1% risk, 2R target, 2 trades a day, done at −2R, flat
 * before the close.
 */
data class DeskConfig(
    val accountSize: Double = 10_000.0,
    val riskPerTradePct: Double = 1.0,
    val maxPositionPct: Double = 100.0,
    val maxTradesPerDay: Int = 2,
    val dailyLossLimitR: Double = 2.0,
    val targetR: Double = 2.0,
    val minRewardRisk: Double = 1.5,
    val openingRangeMinutes: Int = 15,
    val minRelVolume: Double = 1.0,
    val minGapPct: Double = 3.0,
    val maxStopPct: Double = 3.0,
    val minStopPct: Double = 0.15,
    val breakevenAtR: Double = 1.0,
    val trailStyle: TrailStyle = TrailStyle.ATR,
    val trailAtrMult: Double = 2.0,
    val partialAtR: Double? = null,
    val exitOnVwapLoss: Boolean = true,
    val avoidLunch: Boolean = false,
    val noEntriesAfter: LocalTime = LocalTime.of(15, 30),
    val flatBy: LocalTime = LocalTime.of(15, 55),
    val enabledSetups: Set<SetupKind> = SetupKind.values().toSet(),
    val requireMarketRiskOn: Boolean = false
) {
    val riskDollars: Double get() = accountSize * riskPerTradePct / 100.0
    val maxPositionDollars: Double get() = accountSize * maxPositionPct / 100.0

    fun validated(): DeskConfig = copy(
        accountSize = accountSize.coerceIn(100.0, 100_000_000.0),
        riskPerTradePct = riskPerTradePct.coerceIn(0.1, 5.0),
        maxPositionPct = maxPositionPct.coerceIn(5.0, 100.0),
        maxTradesPerDay = maxTradesPerDay.coerceIn(1, 10),
        dailyLossLimitR = dailyLossLimitR.coerceIn(0.5, 10.0),
        targetR = targetR.coerceIn(1.0, 5.0),
        minRewardRisk = minRewardRisk.coerceIn(1.0, 5.0),
        openingRangeMinutes = if (openingRangeMinutes in listOf(5, 15, 30)) openingRangeMinutes else 15,
        minRelVolume = minRelVolume.coerceIn(0.0, 5.0),
        minGapPct = minGapPct.coerceIn(0.5, 20.0),
        maxStopPct = maxStopPct.coerceIn(0.5, 10.0),
        minStopPct = minStopPct.coerceIn(0.05, 1.0),
        breakevenAtR = breakevenAtR.coerceIn(0.5, 3.0),
        trailAtrMult = trailAtrMult.coerceIn(0.5, 5.0),
        partialAtR = partialAtR?.coerceIn(0.5, 3.0)
    )
}

package com.tape.desk.engine

import java.time.LocalDate

data class BacktestTrade(
    val date: LocalDate,
    val kind: SetupKind,
    val entryTs: Long,
    val entry: Double,
    val stop: Double,
    val target: Double,
    val exitTs: Long,
    val exit: Double,
    val reason: ExitReason,
    val r: Double,
    val mfeR: Double,
    val maeR: Double
)

/** Measured outcomes for one setup (or all of them) over the tested sessions. */
data class SetupStats(
    val kind: SetupKind?,
    val sessions: Int,
    val plansArmed: Int,
    val entries: Int,
    val wins: Int,
    val losses: Int,
    val totalR: Double,
    val avgR: Double?,
    val avgWinR: Double?,
    val avgLossR: Double?,
    val profitFactor: Double?,
    val maxDrawdownR: Double,
    val maxConsecutiveLosses: Int,
    val avgMfeR: Double?
) {
    val hitRatePct: Double? get() = if (entries > 0) wins * 100.0 / entries else null
    /** Expectancy per trade in R: what one more trade of this kind has paid on average. */
    val expectancyR: Double? get() = avgR

    companion object {
        fun of(kind: SetupKind?, sessions: Int, plansArmed: Int, trades: List<BacktestTrade>): SetupStats {
            val rs = trades.map { it.r }
            val wins = rs.filter { it > 0.0 }
            val losses = rs.filter { it <= 0.0 }
            var peak = 0.0; var cum = 0.0; var dd = 0.0
            var streak = 0; var maxStreak = 0
            for (r in rs) {
                cum += r
                if (cum > peak) peak = cum
                if (peak - cum > dd) dd = peak - cum
                if (r <= 0.0) { streak++; if (streak > maxStreak) maxStreak = streak } else streak = 0
            }
            val grossWin = wins.sum()
            val grossLoss = -losses.sum()
            return SetupStats(
                kind = kind,
                sessions = sessions,
                plansArmed = plansArmed,
                entries = rs.size,
                wins = wins.size,
                losses = losses.size,
                totalR = rs.sum(),
                avgR = if (rs.isNotEmpty()) rs.average() else null,
                avgWinR = if (wins.isNotEmpty()) wins.average() else null,
                avgLossR = if (losses.isNotEmpty()) losses.average() else null,
                profitFactor = when {
                    rs.isEmpty() -> null
                    grossLoss > 0.0 -> grossWin / grossLoss
                    grossWin > 0.0 -> Double.POSITIVE_INFINITY
                    else -> null
                },
                maxDrawdownR = dd,
                maxConsecutiveLosses = maxStreak,
                avgMfeR = if (trades.isNotEmpty()) trades.map { it.mfeR }.average() else null
            )
        }
    }
}

data class BacktestResult(
    val symbol: String,
    val from: LocalDate?,
    val to: LocalDate?,
    val sessionsTested: Int,
    val warmupSkipped: Int,
    val perSetup: Map<SetupKind, SetupStats>,
    val overall: SetupStats,
    val trades: List<BacktestTrade>,
    val config: DeskConfig,
    val computedAt: Long
) {
    companion object {
        const val METHOD =
            "5-minute bars · entries at the trigger (or the bar's open when it gapped past) · stops assumed hit when a bar's low touches them, before any target in the same bar · no slippage, no fees · one open trade at a time"
    }
}

/**
 * Replays every session in the history through the same [TradeMachine] the
 * live desk runs, with the same config. Each session sees only what came
 * before it: its volume baseline, EMAs, ATR and yesterday's levels are built
 * from earlier sessions, never from the day being tested.
 */
object Backtester {
    private const val PRIOR_SESSIONS_FOR_WARMUP = 3
    private const val VOLUME_CURVE_SESSIONS = 20
    private const val MIN_BARS_PER_SESSION = 30

    fun run(symbol: String, bars5m: List<Bar>, daily: List<Bar>, config: DeskConfig, nowTs: Long): BacktestResult {
        val days = Sessions.splitByDate(bars5m.filter { it.isValid }.sortedBy { it.ts })
            .map { (d, list) -> Sessions.cutDay(d, list) }
            .filter { !Sessions.isWeekend(it.date) }
        val dailyByDate = daily.filter { it.isValid }.associateBy { Sessions.dateOf(it.ts) }.toSortedMap()

        val trades = ArrayList<BacktestTrade>()
        val armedByKind = HashMap<SetupKind, Int>()
        var tested = 0
        var skipped = 0
        val machine = TradeMachine(config)
        val regularHistory = ArrayList<List<Bar>>()

        for ((idx, day) in days.withIndex()) {
            val regular = day.regular
            if (regular.size < MIN_BARS_PER_SESSION) {
                if (regular.isNotEmpty()) regularHistory.add(regular)
                continue
            }
            val curve = VolumeCurve.build(regularHistory.takeLast(VOLUME_CURVE_SESSIONS))
            if (curve == null) {
                skipped++
                regularHistory.add(regular)
                continue
            }
            val prior = regularHistory.takeLast(PRIOR_SESSIONS_FOR_WARMUP).flatten()
            val ctx = dailyContext(day.date, dailyByDate, days, idx)
            val frame = SessionFrame(day.date, regular, day.pre, ctx, config, prior, curve)
            val tl = machine.run(frame, null, config.maxTradesPerDay)
            tested++
            tl.signals.filter { it.type == SignalType.ARMED }.forEach { armedByKind[it.kind] = (armedByKind[it.kind] ?: 0) + 1 }
            for (t in tl.trades) {
                val exit = t.exit ?: continue
                trades.add(
                    BacktestTrade(
                        date = day.date, kind = t.kind, entryTs = t.entryTs, entry = t.entry,
                        stop = t.initialStop, target = t.target, exitTs = t.exitTs ?: t.entryTs,
                        exit = exit, reason = t.exitReason ?: ExitReason.TIME,
                        r = t.r ?: 0.0, mfeR = t.mfeR, maeR = t.maeR
                    )
                )
            }
            regularHistory.add(regular)
        }

        val perSetup = LinkedHashMap<SetupKind, SetupStats>()
        for (k in Setups.PRIORITY) {
            if (k !in config.enabledSetups) continue
            perSetup[k] = SetupStats.of(k, tested, armedByKind[k] ?: 0, trades.filter { it.kind == k })
        }
        val testedDays = days.filter { it.regular.size >= MIN_BARS_PER_SESSION }
        return BacktestResult(
            symbol = symbol,
            from = testedDays.getOrNull(skipped)?.date,
            to = testedDays.lastOrNull()?.date,
            sessionsTested = tested,
            warmupSkipped = skipped,
            perSetup = perSetup,
            overall = SetupStats.of(null, tested, armedByKind.values.sum(), trades),
            trades = trades,
            config = config,
            computedAt = nowTs
        )
    }

    /**
     * Yesterday's levels from the daily bars when present (the official close),
     * else from the last regular 5-minute bar of the previous session.
     */
    fun dailyContext(
        date: LocalDate,
        dailyByDate: java.util.SortedMap<LocalDate, Bar>,
        days: List<Sessions.DayBars>,
        idx: Int
    ): DailyContext {
        val before = dailyByDate.headMap(date)
        val prevDaily = before.values.lastOrNull()
        val prevDate = before.keys.lastOrNull()
        val recent = before.values.toList().takeLast(20)
        val avgVol = if (recent.size >= 5) recent.map { it.volume.toDouble() }.average() else null
        val atrSeries = before.values.toList().takeLast(30)
        val dAtr = if (atrSeries.size >= 15) Indicators.atr(atrSeries, 14).last().takeUnless { it.isNaN() } else null
        if (prevDaily != null) {
            return DailyContext(prevDate, prevDaily.close, prevDaily.high, prevDaily.low, avgVol, dAtr)
        }
        // Fallback: the previous session's own regular bars.
        val prevDay = days.subList(0, idx).lastOrNull { it.regular.isNotEmpty() } ?: return DailyContext()
        return DailyContext(
            prevDay.date,
            prevDay.regular.last().close,
            prevDay.regular.maxOf { it.high },
            prevDay.regular.minOf { it.low },
            avgVol, dAtr
        )
    }
}

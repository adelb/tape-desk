package com.tape.desk.engine

/**
 * A ready-to-place trade: buy-stop at [trigger], protective stop at [stop],
 * target at [target]. Level plans (ORB, gap, HOD, red-to-green) persist until
 * their window closes; pattern plans (reclaim, pullbacks) expire after
 * [maxBarsToTrigger] bars if price does not follow through.
 */
data class Plan(
    val kind: SetupKind,
    val trigger: Double,
    val stop: Double,
    val target: Double,
    val armedIndex: Int,
    val armedTs: Long,
    val expiresTs: Long,
    val maxBarsToTrigger: Int?,
    val reason: String,
    val cautions: List<String>
) {
    val risk: Double get() = trigger - stop
    val riskPct: Double get() = risk / trigger * 100.0
    val rewardRisk: Double get() = if (risk > 0.0) (target - trigger) / risk else Double.NaN
    val isLevelPlan: Boolean get() = maxBarsToTrigger == null

    fun sameLevels(other: Plan): Boolean =
        kind == other.kind && trigger == other.trigger && stop == other.stop
}

/** Why a setup is or is not armed right now — shown verbatim on the desk. */
sealed class SetupStatus(val kind: SetupKind, val text: String) {
    class Armed(val plan: Plan) : SetupStatus(plan.kind, plan.reason)
    class Waiting(kind: SetupKind, text: String) : SetupStatus(kind, text)
    class Blocked(kind: SetupKind, text: String) : SetupStatus(kind, text)
    class Done(kind: SetupKind, text: String) : SetupStatus(kind, text)
}

object Setups {
    /** The order in which simultaneous triggers are taken. */
    val PRIORITY: List<SetupKind> = listOf(
        SetupKind.GAP_GO, SetupKind.ORB, SetupKind.RED_TO_GREEN, SetupKind.VWAP_RECLAIM,
        SetupKind.VWAP_PULLBACK, SetupKind.HOD_BREAK, SetupKind.EMA_PULLBACK
    )

    private const val TICK = 0.01
    private const val PATTERN_BARS = 3
    private const val GAP_RVOL = 1.5
    private const val HOD_RVOL = 1.5
    private const val HOD_REACH_PCT = 1.5
    private const val R2G_REACH_PCT = 0.5

    /**
     * Evaluates one setup at the close of bar [i]. Never throws; a missing
     * series simply reads as "waiting".
     */
    fun evaluate(f: SessionFrame, i: Int, kind: SetupKind, armedOrb: Plan? = null): SetupStatus {
        if (i < 0 || i >= f.n) return SetupStatus.Waiting(kind, "No bars yet")
        return try {
            when (kind) {
                SetupKind.ORB -> orb(f, i)
                SetupKind.GAP_GO -> gapGo(f, i)
                SetupKind.VWAP_RECLAIM -> vwapReclaim(f, i)
                SetupKind.VWAP_PULLBACK -> vwapPullback(f, i)
                SetupKind.HOD_BREAK -> hodBreak(f, i, armedOrb)
                SetupKind.RED_TO_GREEN -> redToGreen(f, i)
                SetupKind.EMA_PULLBACK -> emaPullback(f, i)
            }
        } catch (_: Exception) {
            SetupStatus.Waiting(kind, "Not enough data")
        }
    }

    // ---- individual setups -------------------------------------------------

    private fun orb(f: SessionFrame, i: Int): SetupStatus {
        val k = SetupKind.ORB
        if (!f.orComplete(i)) return SetupStatus.Waiting(k, "Opening range forms until 9:${30 + f.orMinutes}")
        if (f.endMinute(i) > 120) return SetupStatus.Done(k, "Window closed at 11:30")
        val orH = f.orHigh!!; val orL = f.orLow!!
        val c = f.bars[i].close
        if (!f.aboveVwap(i)) return SetupStatus.Waiting(k, "Closed below VWAP ${Num.price(f.vwap[i])}")
        if (c > orH) return SetupStatus.Blocked(k, "Already above range high ${Num.price(orH)} — no chase")
        val rv = f.relVolume(i)
        val volCheck = volumeGate(k, rv, f.config.minRelVolume)
        if (volCheck != null) return volCheck
        val reason = "Range ${Num.price(orL)}–${Num.price(orH)} (${f.orMinutes}m) · above VWAP ${Num.price(f.vwap[i])} · RVOL ${Num.ratio(rv!!)}"
        return finalize(f, i, k, orH + TICK, orL, reason, expiresAtMinute(f, 120), null)
    }

    private fun gapGo(f: SessionFrame, i: Int): SetupStatus {
        val k = SetupKind.GAP_GO
        val gap = f.gapPct ?: return SetupStatus.Waiting(k, "No previous close to measure the gap")
        if (gap < f.config.minGapPct) return SetupStatus.Waiting(k, "Gap ${Num.signedPct(gap)} under ${Num.pct(f.config.minGapPct)}")
        if (f.endMinute(i) > 30) return SetupStatus.Done(k, "Window closed at 10:00")
        val first = f.bars[0]
        val level = maxOf(first.high, f.preHigh ?: 0.0)
        val c = f.bars[i].close
        if (c > level) return SetupStatus.Blocked(k, "Already above ${Num.price(level)} — no chase")
        if (!f.aboveVwap(i)) return SetupStatus.Waiting(k, "Closed below VWAP ${Num.price(f.vwap[i])}")
        val rv = f.relVolume(i)
        val volCheck = volumeGate(k, rv, maxOf(f.config.minRelVolume, GAP_RVOL))
        if (volCheck != null) return volCheck
        val src = if (level == first.high) "first 5m high" else "pre-market high"
        val reason = "Gap ${Num.signedPct(gap)} · $src ${Num.price(level)} · first bar low ${Num.price(first.low)} · RVOL ${Num.ratio(rv!!)}"
        return finalize(f, i, k, level + TICK, first.low, reason, expiresAtMinute(f, 30), null)
    }

    private fun vwapReclaim(f: SessionFrame, i: Int): SetupStatus {
        val k = SetupKind.VWAP_RECLAIM
        val m = f.endMinute(i)
        if (m < 15) return SetupStatus.Waiting(k, "Starts 9:45")
        if (m > 330) return SetupStatus.Done(k, "Window closed at 15:00")
        if (i < 3) return SetupStatus.Waiting(k, "Needs 3 bars under VWAP first")
        val below = (1..3).all { f.bars[i - it].close < f.vwap[i - it] }
        if (!below) return SetupStatus.Waiting(k, if (f.aboveVwap(i)) "Holding above VWAP — nothing to reclaim" else "Under VWAP for fewer than 3 bars")
        val b = f.bars[i]
        if (!(b.close > f.vwap[i])) return SetupStatus.Waiting(k, "Under VWAP ${Num.price(f.vwap[i])} for ${countBelow(f, i)} bars")
        val avgV = f.avgVolumeBefore(i, 3)
        if (!avgV.isNaN() && b.volume < 1.2 * avgV) return SetupStatus.Blocked(k, "Reclaim bar volume ${Num.ratio(b.volume / avgV)} of prior bars — needs 1.2×")
        val base = Indicators.lowestLow(f.bars, i, 4)
        val reason = "Closed ${Num.price(b.close)} over VWAP ${Num.price(f.vwap[i])} after ${countBelow(f, i - 1) } bars under · base ${Num.price(base)}"
        return finalize(f, i, k, b.high + TICK, base, reason, expiresAtMinute(f, 330), PATTERN_BARS)
    }

    private fun vwapPullback(f: SessionFrame, i: Int): SetupStatus {
        val k = SetupKind.VWAP_PULLBACK
        val m = f.endMinute(i)
        if (m < 30) return SetupStatus.Waiting(k, "Starts 10:00")
        if (m > 330) return SetupStatus.Done(k, "Window closed at 15:00")
        if (i < 3) return SetupStatus.Waiting(k, "Needs an uptrend first")
        val e9 = f.ema9[i]; val e20 = f.ema20[i]
        if (e9.isNaN() || e20.isNaN()) return SetupStatus.Waiting(k, "EMAs warming up")
        if (e9 <= e20) return SetupStatus.Waiting(k, "9 EMA under 20 EMA — no uptrend")
        val wasAbove = (1..3).all { f.bars[i - it].close > f.vwap[i - it] }
        if (!wasAbove) return SetupStatus.Waiting(k, "Not holding above VWAP")
        val b = f.bars[i]
        val v = f.vwap[i]
        if (b.low > v * 1.001) return SetupStatus.Waiting(k, "Above VWAP ${Num.price(v)}, no touch yet")
        if (b.close <= v) return SetupStatus.Waiting(k, "Touched VWAP but closed under it")
        val a = f.atr[i]
        val stop = if (a.isNaN()) b.low else b.low - 0.1 * a
        val reason = "Uptrend (9 EMA ${Num.price(e9)} > 20 EMA ${Num.price(e20)}) · touched VWAP ${Num.price(v)}, closed ${Num.price(b.close)}"
        return finalize(f, i, k, b.high + TICK, stop, reason, expiresAtMinute(f, 330), PATTERN_BARS)
    }

    private fun hodBreak(f: SessionFrame, i: Int, armedOrb: Plan?): SetupStatus {
        val k = SetupKind.HOD_BREAK
        val m = f.endMinute(i)
        if (m < 30) return SetupStatus.Waiting(k, "Starts 10:00")
        if (m > 330) return SetupStatus.Done(k, "Window closed at 15:00")
        val h = f.hod[i]
        if (f.orHigh != null && h == f.orHigh && armedOrb != null) return SetupStatus.Waiting(k, "Same level as the ORB plan")
        if (!f.aboveVwap(i)) return SetupStatus.Waiting(k, "Closed below VWAP ${Num.price(f.vwap[i])}")
        val c = f.bars[i].close
        val reach = (h - c) / h * 100.0
        if (reach > HOD_REACH_PCT) return SetupStatus.Waiting(k, "High ${Num.price(h)} is ${Num.pct(reach)} away")
        val rv = f.relVolume(i)
        val volCheck = volumeGate(k, rv, maxOf(f.config.minRelVolume, HOD_RVOL))
        if (volCheck != null) return volCheck
        val stop = Indicators.lowestLow(f.bars, i, 6)
        val reason = "Within ${Num.pct(reach)} of high ${Num.price(h)} · above VWAP · RVOL ${Num.ratio(rv!!)} · 30m low ${Num.price(stop)}"
        return finalize(f, i, k, h + TICK, stop, reason, expiresAtMinute(f, 330), null)
    }

    private fun redToGreen(f: SessionFrame, i: Int): SetupStatus {
        val k = SetupKind.RED_TO_GREEN
        val pc = f.daily.prevClose ?: return SetupStatus.Waiting(k, "No previous close")
        val o = f.open ?: return SetupStatus.Waiting(k, "No open yet")
        if (o >= pc) return SetupStatus.Done(k, "Opened green (${Num.price(o)} ≥ ${Num.price(pc)})")
        val m = f.endMinute(i)
        if (m < 5) return SetupStatus.Waiting(k, "Starts 9:35")
        if (m > 270) return SetupStatus.Done(k, "Window closed at 14:00")
        val c = f.bars[i].close
        if (c > pc) return SetupStatus.Blocked(k, "Already green — no chase")
        val gapTo = (pc - c) / pc * 100.0
        if (gapTo > R2G_REACH_PCT) return SetupStatus.Waiting(k, "Yesterday's close ${Num.price(pc)} is ${Num.pct(gapTo)} above")
        val rv = f.relVolume(i)
        val volCheck = volumeGate(k, rv, f.config.minRelVolume)
        if (volCheck != null) return volCheck
        val stop = Indicators.lowestLow(f.bars, i, 6)
        val reason = "Opened ${Num.price(o)} under yesterday's ${Num.price(pc)}, now ${Num.price(c)} · RVOL ${Num.ratio(rv!!)} · 30m low ${Num.price(stop)}"
        return finalize(f, i, k, pc + TICK, stop, reason, expiresAtMinute(f, 270), null)
    }

    private fun emaPullback(f: SessionFrame, i: Int): SetupStatus {
        val k = SetupKind.EMA_PULLBACK
        val m = f.endMinute(i)
        if (m < 30) return SetupStatus.Waiting(k, "Starts 10:00")
        if (m > 330) return SetupStatus.Done(k, "Window closed at 15:00")
        val e9 = f.ema9[i]; val e20 = f.ema20[i]
        if (e9.isNaN() || e20.isNaN()) return SetupStatus.Waiting(k, "EMAs warming up")
        if (e9 <= e20) return SetupStatus.Waiting(k, "9 EMA under 20 EMA — no uptrend")
        if (!f.aboveVwap(i)) return SetupStatus.Waiting(k, "Closed below VWAP ${Num.price(f.vwap[i])}")
        val freshHigh = i >= 12 && f.hod[i] > f.hod[i - 12]
        if (!freshHigh) return SetupStatus.Waiting(k, "No new high in the last hour")
        val b = f.bars[i]
        if (b.low > e9) return SetupStatus.Waiting(k, "Riding above 9 EMA ${Num.price(e9)}, no touch yet")
        if (b.close <= e9) return SetupStatus.Waiting(k, "Closed under 9 EMA ${Num.price(e9)}")
        val a = f.atr[i]
        val stop = if (a.isNaN()) b.low else b.low - 0.1 * a
        val reason = "Uptrend · fresh high ${Num.price(f.hod[i])} · touched 9 EMA ${Num.price(e9)}, closed ${Num.price(b.close)}"
        return finalize(f, i, k, b.high + TICK, stop, reason, expiresAtMinute(f, 330), PATTERN_BARS)
    }

    // ---- shared pieces -----------------------------------------------------

    private fun volumeGate(kind: SetupKind, rv: Double?, min: Double): SetupStatus? {
        if (rv == null) return SetupStatus.Blocked(kind, "No volume baseline yet (needs ${VolumeCurve.MIN_SESSIONS} sessions)")
        if (rv < min) return SetupStatus.Blocked(kind, "RVOL ${Num.ratio(rv)} under ${Num.ratio(min)}")
        return null
    }

    private fun countBelow(f: SessionFrame, i: Int): Int {
        var c = 0
        var k = i
        while (k >= 0 && f.bars[k].close < f.vwap[k]) { c++; k-- }
        return c
    }

    private fun expiresAtMinute(f: SessionFrame, minute: Int): Long =
        Sessions.regularStart(f.date) + minute * 60L

    /**
     * Applies the shared quality rails and builds the plan: stop below the
     * trigger, within the stop-width limits, the target at the configured R,
     * and every caution the numbers raise.
     */
    private fun finalize(
        f: SessionFrame, i: Int, kind: SetupKind,
        trigger: Double, rawStop: Double, reason: String,
        expiresTs: Long, maxBars: Int?
    ): SetupStatus {
        val cfg = f.config
        if (rawStop >= trigger) return SetupStatus.Blocked(kind, "Stop ${Num.price(rawStop)} is not below entry ${Num.price(trigger)}")
        var stop = rawStop
        val cautions = ArrayList<String>()
        val rawPct = (trigger - stop) / trigger * 100.0
        if (rawPct > cfg.maxStopPct) {
            return SetupStatus.Blocked(kind, "Stop ${Num.pct(rawPct)} away — wider than the ${Num.pct(cfg.maxStopPct)} limit")
        }
        if (rawPct < cfg.minStopPct) {
            stop = trigger * (1.0 - cfg.minStopPct / 100.0)
            cautions.add("Stop widened to ${Num.pct(cfg.minStopPct)} — the natural stop was inside noise")
        }
        val risk = trigger - stop
        val target = trigger + cfg.targetR * risk

        // Room: resistance sitting between entry and target.
        val walls = ArrayList<Pair<String, Double>>()
        f.daily.prevHigh?.let { walls.add("Yesterday's high" to it) }
        f.preHigh?.let { walls.add("Pre-market high" to it) }
        if (f.hod[i] > trigger) walls.add("Session high" to f.hod[i])
        for ((name, level) in walls) {
            if (level > trigger && level < target) {
                val atR = (level - trigger) / risk
                if (atR < cfg.minRewardRisk) cautions.add("$name ${Num.price(level)} sits at ${String.format(java.util.Locale.US, "%.1f", atR)}R — under the ${String.format(java.util.Locale.US, "%.1f", cfg.minRewardRisk)}R minimum")
                else cautions.add("$name ${Num.price(level)} at ${String.format(java.util.Locale.US, "%.1f", atR)}R before target")
            }
        }
        val a = f.atr[i]
        if (!a.isNaN() && a > 0.0 && !f.vwap[i].isNaN()) {
            val ext = (trigger - f.vwap[i]) / a
            if (ext > 3.0) cautions.add("Extended: entry ${String.format(java.util.Locale.US, "%.1f", ext)} ATR above VWAP")
        }
        val rsi = f.rsi[i]
        if (!rsi.isNaN() && rsi > 75.0) cautions.add("RSI ${String.format(java.util.Locale.US, "%.0f", rsi)} — overbought")
        val dAtr = f.daily.dailyAtr
        if (dAtr != null && dAtr > 0.0) {
            val used = (f.hod[i] - f.lod[i]) / dAtr
            if (used > 1.0) cautions.add("Day range already ${String.format(java.util.Locale.US, "%.1f", used)}× a normal day's ATR")
        }
        val sizing = Risk.size(cfg, trigger, stop)
        if (sizing.shares == 0) cautions.add(sizing.note ?: "Stop too wide for the risk budget")
        else sizing.note?.let { cautions.add(it) }

        val plan = Plan(
            kind = kind,
            trigger = round2(trigger),
            stop = round2(stop),
            target = round2(target),
            armedIndex = i,
            armedTs = f.endTs(i),
            expiresTs = expiresTs,
            maxBarsToTrigger = maxBars,
            reason = reason,
            cautions = cautions
        )
        return SetupStatus.Armed(plan)
    }

    private fun round2(x: Double): Double = Math.round(x * 100.0) / 100.0
}

package com.tape.desk.engine

import java.time.LocalTime

enum class SignalType(val label: String) {
    ARMED("Armed"),
    UPDATED("Plan updated"),
    EXPIRED("Expired"),
    INVALIDATED("Invalidated"),
    ENTRY("Entry"),
    MISSED("Missed"),
    PARTIAL("Partial"),
    STOP_MOVED("Stop moved"),
    EXIT("Exit")
}

enum class ExitReason(val label: String, val short: String) {
    STOP("Stop hit", "Stop"),
    BREAKEVEN("Breakeven stop", "Breakeven"),
    TRAIL("Trailing stop", "Trail"),
    TARGET("Target hit", "Target"),
    VWAP_LOSS("Closed under VWAP", "VWAP loss"),
    TIME("Time exit", "Time")
}

/** One dated fact the desk emits; the notification text is [text] verbatim. */
data class Signal(
    val type: SignalType,
    val kind: SetupKind,
    val ts: Long,
    val price: Double,
    val text: String,
    val exitReason: ExitReason? = null
) {
    /** Stable identity — type, setup and bar — so a revised print updates a signal instead of duplicating it. */
    val key: String get() = "${type.name}:${kind.name}:$ts"
}

/** A trade the engine took, with the full management trail. */
data class Trade(
    val kind: SetupKind,
    val entryTs: Long,
    val entryIndex: Int,
    val entry: Double,
    val initialStop: Double,
    val target: Double,
    val shares: Int,
    val stop: Double,
    val highestClose: Double,
    val partialPrice: Double?,
    val mfe: Double,
    val mae: Double,
    val exitTs: Long? = null,
    val exit: Double? = null,
    val exitReason: ExitReason? = null
) {
    val isOpen: Boolean get() = exit == null
    val risk: Double get() = entry - initialStop

    /** Realized R; blended when half was sold at the partial level. */
    val r: Double?
        get() {
            val x = exit ?: return null
            val full = Risk.r(entry, initialStop, x)
            val p = partialPrice ?: return full
            return 0.5 * Risk.r(entry, initialStop, p) + 0.5 * full
        }

    /** Unrealized R at [price] on the remaining shares. */
    fun openR(price: Double): Double = Risk.r(entry, initialStop, price)
    val mfeR: Double get() = Risk.r(entry, initialStop, mfe)
    val maeR: Double get() = Risk.r(entry, initialStop, mae)
    val pnl: Double? get() = r?.let { it * risk * shares }
}

/** The complete read of one session for one symbol. */
data class Timeline(
    val armed: List<Plan>,
    val trades: List<Trade>,
    val signals: List<Signal>,
    val statuses: Map<SetupKind, SetupStatus>,
    val entriesTaken: Int
) {
    val open: Trade? get() = trades.firstOrNull { it.isOpen }
    val closed: List<Trade> get() = trades.filter { !it.isOpen }
    val realizedR: Double get() = closed.sumOf { it.r ?: 0.0 }
}

/**
 * Walks a session bar by bar. Plans are armed at bar closes; fills are
 * evaluated inside every bar against its high and low, the way resting
 * buy-stop and stop-loss orders fill. The same walk serves the live desk
 * (with the forming bar appended for fills only) and the backtester, so the
 * two can never disagree.
 */
class TradeMachine(private val config: DeskConfig) {

    companion object {
        /** A fill this far above the trigger is a chase — the plan is marked missed instead. */
        const val MAX_CHASE_PCT = 0.5
    }

    private class State {
        val armed = LinkedHashMap<SetupKind, Plan>()
        val dead = HashSet<SetupKind>()
        val trades = ArrayList<Trade>()
        val signals = ArrayList<Signal>()
        val statuses = LinkedHashMap<SetupKind, SetupStatus>()
        var open: Trade? = null
        var entries = 0
    }

    fun run(frame: SessionFrame, forming: Bar? = null, maxEntries: Int = config.maxTradesPerDay): Timeline {
        val s = State()
        val flatByTs = Sessions.at(frame.date, config.flatBy)
        for (i in 0 until frame.n) {
            val bar = frame.bars[i]
            val open = s.open
            if (open != null) manage(s, open, bar, i, frame, flatByTs, completed = true)
            if (s.open == null && s.entries < maxEntries) tryTriggers(s, bar, i, frame)
            expireAndInvalidate(s, bar, i, frame.bucketSeconds)
            val inTrade = s.open
            if (inTrade != null) {
                for (k in config.enabledSetups) s.statuses[k] = SetupStatus.Waiting(k, "In the ${inTrade.kind.short} trade")
            } else if (s.entries < maxEntries && entryAllowedAt(frame.endTs(i))) {
                arm(s, frame, i)
            } else if (s.open == null && s.entries >= maxEntries) {
                for (k in config.enabledSetups) s.statuses[k] = SetupStatus.Done(k, "$maxEntries of $maxEntries entries taken")
                s.armed.clear()
            } else if (s.open == null) {
                for (k in config.enabledSetups) s.statuses[k] = SetupStatus.Done(k, entryClosedReason(frame.endTs(i)))
                s.armed.clear()
            }
        }
        if (forming != null) {
            val i = frame.n
            val open = s.open
            if (open != null) manage(s, open, forming, i, frame, flatByTs, completed = false)
            if (s.open == null && s.entries < maxEntries) tryTriggers(s, forming, i, frame)
        }
        return Timeline(
            armed = s.armed.values.toList(),
            trades = s.trades.toList(),
            signals = s.signals.toList(),
            statuses = s.statuses.toMap(),
            entriesTaken = s.entries
        )
    }

    // ---- entries -----------------------------------------------------------

    private fun entryAllowedAt(ts: Long): Boolean {
        val t = Sessions.timeOf(ts)
        if (!t.isBefore(config.noEntriesAfter)) return false
        if (config.avoidLunch && !t.isBefore(LocalTime.of(11, 30)) && t.isBefore(LocalTime.of(13, 30))) return false
        return true
    }

    private fun entryClosedReason(ts: Long): String {
        val t = Sessions.timeOf(ts)
        return if (!t.isBefore(config.noEntriesAfter)) "No new entries after ${config.noEntriesAfter}"
        else "Lunch window — no new entries until 13:30"
    }

    private fun tryTriggers(s: State, bar: Bar, i: Int, frame: SessionFrame) {
        for (kind in Setups.PRIORITY) {
            val plan = s.armed[kind] ?: continue
            if (plan.armedIndex >= i) continue
            if (bar.high < plan.trigger) continue
            val fill = if (bar.open > plan.trigger) bar.open else plan.trigger
            s.armed.remove(kind)
            if (fill > plan.trigger * (1.0 + MAX_CHASE_PCT / 100.0)) {
                s.signals.add(Signal(SignalType.MISSED, kind, bar.ts, fill,
                    "${kind.short} missed — opened ${Num.price(fill)}, ${Num.pct((fill / plan.trigger - 1.0) * 100.0)} above the ${Num.price(plan.trigger)} trigger"))
                if (plan.isLevelPlan) s.dead.add(kind)
                continue
            }
            val sizing = Risk.size(config, fill, plan.stop)
            val trade = Trade(
                kind = kind, entryTs = bar.ts, entryIndex = i, entry = fill,
                initialStop = plan.stop, target = plan.target, shares = sizing.shares,
                stop = plan.stop, highestClose = fill, partialPrice = null,
                mfe = fill, mae = fill
            )
            s.entries++
            s.signals.add(Signal(SignalType.ENTRY, kind, bar.ts, fill,
                "${kind.short} entry ${Num.price(fill)} · stop ${Num.price(plan.stop)} · target ${Num.price(plan.target)} · ${sizing.shares} sh"))
            s.open = trade
            s.trades.add(trade)
            // Other plans stand down while a trade is on.
            s.armed.clear()
            // Same-bar risk: a bar that crosses the trigger and the stop is taken as stopped.
            manageEntryBar(s, trade, bar, frame, i)
            return
        }
    }

    // ---- management --------------------------------------------------------

    private fun manageEntryBar(s: State, t: Trade, bar: Bar, frame: SessionFrame, i: Int) {
        var trade = t.copy(mfe = maxOf(t.mfe, bar.high), mae = minOf(t.mae, bar.low))
        if (bar.low <= trade.stop) {
            close(s, trade, bar, trade.stop, ExitReason.STOP)
            return
        }
        if (bar.high >= trade.target) {
            close(s, trade, bar, trade.target, ExitReason.TARGET)
            return
        }
        if (i >= frame.n) { replaceOpen(s, trade); return } // forming bar: fills only
        trade = updateAtClose(s, trade, bar, frame, i, completed = true) ?: return
        replaceOpen(s, trade)
    }

    private fun manage(s: State, t: Trade, bar: Bar, i: Int, frame: SessionFrame, flatByTs: Long, completed: Boolean) {
        var trade = t.copy(mfe = maxOf(t.mfe, bar.high), mae = minOf(t.mae, bar.low))

        // Gaps through a level fill at the open.
        if (bar.open <= trade.stop) { close(s, trade, bar, bar.open, stopReason(trade)); return }
        if (bar.open >= trade.target) { close(s, trade, bar, bar.open, ExitReason.TARGET); return }
        if (bar.low <= trade.stop) { close(s, trade, bar, trade.stop, stopReason(trade)); return }

        val partialAt = config.partialAtR
        if (partialAt != null && trade.partialPrice == null) {
            val level = trade.entry + partialAt * trade.risk
            if (bar.high >= level) {
                trade = trade.copy(partialPrice = level)
                s.signals.add(Signal(SignalType.PARTIAL, trade.kind, bar.ts, level,
                    "${trade.kind.short} half off at ${Num.price(level)} (+${String.format(java.util.Locale.US, "%.1f", partialAt)}R)"))
                // Half booked: the rest rides risk-free from here.
                if (trade.stop < trade.entry) {
                    trade = trade.copy(stop = trade.entry)
                    s.signals.add(Signal(SignalType.STOP_MOVED, trade.kind, bar.ts, trade.entry,
                        "${trade.kind.short} stop to ${Num.price(trade.entry)} (breakeven) after the partial"))
                }
            }
        }
        if (bar.high >= trade.target) { close(s, trade, bar, trade.target, ExitReason.TARGET); return }

        if (!completed) { replaceOpen(s, trade); return }

        if (bar.ts + frame.bucketSeconds >= flatByTs) { close(s, trade, bar, bar.close, ExitReason.TIME); return }
        if (config.exitOnVwapLoss && i < frame.n && !frame.vwap[i].isNaN() && bar.close < frame.vwap[i]) {
            close(s, trade, bar, bar.close, ExitReason.VWAP_LOSS); return
        }
        trade = updateAtClose(s, trade, bar, frame, i, completed = true) ?: return
        replaceOpen(s, trade)
    }

    /** Breakeven and trailing logic at a completed bar's close. Returns null when the trade was closed. */
    private fun updateAtClose(s: State, t: Trade, bar: Bar, frame: SessionFrame, i: Int, completed: Boolean): Trade? {
        if (!completed) return t
        var trade = t.copy(highestClose = maxOf(t.highestClose, bar.close))
        val progressR = (bar.close - trade.entry) / trade.risk
        var newStop = trade.stop
        if (progressR >= config.breakevenAtR && newStop < trade.entry) newStop = trade.entry
        when (config.trailStyle) {
            TrailStyle.ATR -> {
                val a = if (i < frame.n) frame.atr[i] else Double.NaN
                if (progressR >= config.breakevenAtR && !a.isNaN() && a > 0.0) {
                    val trail = trade.highestClose - config.trailAtrMult * a
                    if (trail > newStop) newStop = trail
                }
            }
            TrailStyle.EMA9 -> {
                val e = if (i < frame.n) frame.ema9[i] else Double.NaN
                if (progressR >= config.breakevenAtR && !e.isNaN() && bar.close < e) {
                    close(s, trade, bar, bar.close, ExitReason.TRAIL)
                    return null
                }
            }
            TrailStyle.NONE -> Unit
        }
        if (newStop > trade.stop + 1e-9) {
            val rounded = Math.round(newStop * 100.0) / 100.0
            if (rounded > trade.stop) {
                val label = if (rounded == trade.entry) "breakeven" else "trail"
                s.signals.add(Signal(SignalType.STOP_MOVED, trade.kind, bar.ts + frame.bucketSeconds, rounded,
                    "${trade.kind.short} stop to ${Num.price(rounded)} ($label) · locked ${Num.r(Risk.r(trade.entry, trade.initialStop, rounded))}"))
                trade = trade.copy(stop = rounded)
            }
        }
        return trade
    }

    private fun stopReason(t: Trade): ExitReason = when {
        t.stop > t.entry -> ExitReason.TRAIL
        t.stop == t.entry && t.stop > t.initialStop -> ExitReason.BREAKEVEN
        else -> ExitReason.STOP
    }

    private fun close(s: State, t: Trade, bar: Bar, price: Double, reason: ExitReason) {
        val done = t.copy(exitTs = bar.ts, exit = price, exitReason = reason,
            mfe = maxOf(t.mfe, price), mae = minOf(t.mae, price))
        replaceOpen(s, done)
        s.open = null
        val r = done.r ?: Double.NaN
        s.signals.add(Signal(SignalType.EXIT, t.kind, bar.ts, price,
            "${t.kind.short} exit ${Num.price(price)} — ${reason.label} · ${Num.r(r)}", reason))
    }

    private fun replaceOpen(s: State, t: Trade) {
        val idx = s.trades.indexOfLast { it.entryTs == t.entryTs && it.kind == t.kind }
        if (idx >= 0) s.trades[idx] = t else s.trades.add(t)
        s.open = if (t.isOpen) t else null
    }

    // ---- plans -------------------------------------------------------------

    private fun expireAndInvalidate(s: State, bar: Bar, i: Int, bucketSeconds: Long) {
        val it = s.armed.entries.iterator()
        while (it.hasNext()) {
            val (kind, plan) = it.next()
            when {
                bar.ts + bucketSeconds > plan.expiresTs -> {
                    it.remove()
                    s.signals.add(Signal(SignalType.EXPIRED, kind, bar.ts, plan.trigger, "${kind.short} plan expired — window closed"))
                    s.dead.add(kind)
                }
                plan.maxBarsToTrigger != null && i - plan.armedIndex >= plan.maxBarsToTrigger -> {
                    it.remove()
                    s.signals.add(Signal(SignalType.EXPIRED, kind, bar.ts, plan.trigger,
                        "${kind.short} plan expired — ${Num.price(plan.trigger)} not taken within ${plan.maxBarsToTrigger * 5} minutes"))
                }
                bar.close < plan.stop -> {
                    it.remove()
                    s.signals.add(Signal(SignalType.INVALIDATED, kind, bar.ts, bar.close,
                        "${kind.short} invalidated — closed ${Num.price(bar.close)} under the ${Num.price(plan.stop)} stop"))
                    if (plan.isLevelPlan) s.dead.add(kind)
                }
            }
        }
    }

    private fun arm(s: State, frame: SessionFrame, i: Int) {
        val orb = s.armed[SetupKind.ORB]
        for (kind in Setups.PRIORITY) {
            if (kind !in config.enabledSetups) continue
            if (kind in s.dead) {
                s.statuses[kind] = SetupStatus.Done(kind, "Done for today")
                continue
            }
            val status = Setups.evaluate(frame, i, kind, orb)
            s.statuses[kind] = status
            val plan = (status as? SetupStatus.Armed)?.plan
            val existing = s.armed[kind]
            when {
                plan == null -> {
                    // An armed plan keeps waiting for its trigger while the arming
                    // conditions pause; it leaves only by trigger, expiry or invalidation.
                    if (existing != null) s.statuses[kind] = SetupStatus.Armed(existing)
                }
                existing == null -> {
                    s.armed[kind] = plan
                    s.signals.add(Signal(SignalType.ARMED, kind, plan.armedTs, plan.trigger, armedText(plan)))
                }
                existing.sameLevels(plan) -> {
                    // Keep the original arming bar so the trigger check stays honest.
                    s.armed[kind] = plan.copy(armedIndex = existing.armedIndex, armedTs = existing.armedTs)
                    s.statuses[kind] = SetupStatus.Armed(s.armed.getValue(kind))
                }
                else -> {
                    s.armed[kind] = plan
                    s.signals.add(Signal(SignalType.UPDATED, kind, plan.armedTs, plan.trigger, armedText(plan)))
                }
            }
        }
    }

    private fun armedText(p: Plan): String {
        val sizing = Risk.size(config, p.trigger, p.stop)
        val size = if (sizing.shares > 0) "${sizing.shares} sh" else "size 0"
        return "${p.kind.short} armed — buy stop ${Num.price(p.trigger)} · stop ${Num.price(p.stop)} (${Num.pct(p.riskPct)}) · target ${Num.price(p.target)} · $size"
    }
}

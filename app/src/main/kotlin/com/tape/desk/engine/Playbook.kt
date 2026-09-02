package com.tape.desk.engine

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the desk tells the trader to do with this name at this print. */
enum class Action(val label: String) {
    BUY("Buy now"),
    BUY_STOP("Place a buy stop"),
    WAIT("Wait"),
    STAND_ASIDE("Stand aside"),
    HOLD("Hold"),
    SELL("Sell now"),
    TAKE_PROFIT("Take profit")
}

enum class Confidence(val label: String) { HIGH("High"), MEDIUM("Medium"), LOW("Low") }

/** The buy order, fully specified: where, how, how much, and until when. */
data class BuyPlan(
    val kind: SetupKind,
    val entry: Double,
    val entryText: String,
    val stop: Double,
    val target: Double,
    val shares: Int,
    val cost: Double,
    val riskDollars: Double,
    val rewardRisk: Double,
    val riskPct: Double,
    val expiresTs: Long,
    val sizingNote: String?
)

/** Every way the position gets sold, in the engine's own order of precedence. */
data class SellPlan(
    val stop: Double,
    val stopPct: Double,
    val target: Double,
    val partialAt: Double?,
    val breakevenAt: Double?,
    val trail: String,
    val vwapExit: Double?,
    val flatBy: LocalTime
)

/**
 * The desk's verdict on one name at one print: the action, how much the
 * measured facts back it, the order to place or the exit to take, and the
 * reasons with their numbers. Rebuilt every poll from the live read, the
 * daily backdrop, the armed plans, the open trade and the replay; nothing
 * is remembered between polls.
 */
data class Verdict(
    val action: Action,
    val confidence: Confidence,
    /** One line a trader can act on: "Rest a buy stop at 10.26 · stop 10.05 · target 10.68 · 476 sh". */
    val headline: String,
    /** The measured reasons, strongest first, each with its numbers. */
    val why: List<String>,
    /** WAIT / STAND_ASIDE: what must happen before buying. BUY / HOLD: what flips the verdict. */
    val conditions: List<String>,
    val buy: BuyPlan?,
    val sell: SellPlan?,
    val price: Double,
    val ts: Long,
    /** Where the verdict came from: the bar, the plan, the replay. */
    val basis: String
)

/**
 * Turns everything the desk measured into one instruction. The rules are
 * the desk's own: an open trade is managed by the engine's exits, an armed
 * plan is an order to rest, a defensive read stands the trader aside, and
 * without a plan the verdict says what has to change. Every threshold is a
 * named constant; every figure in the text is one that was measured.
 */
object Playbook {
    /** A print this many ATRs past the trigger is extended — wait for a pullback instead of chasing. */
    const val EXTENDED_ATR_MULT = 1.0
    /** Without an ATR, a print this far over the trigger still counts as "through it". */
    const val EXTENDED_FALLBACK_PCT = 0.5

    // Confidence arithmetic, in the open.
    const val BIAS_CONSTRUCTIVE_POINTS = 2
    const val BIAS_DEFENSIVE_POINTS = -2
    const val BACKDROP_POINTS = 1
    const val REGIME_POINTS = 1
    const val EVIDENCE_POINTS = 1
    const val EVIDENCE_MIN_ENTRIES = 5
    const val EVIDENCE_GOOD_HIT_PCT = 55.0
    const val EVIDENCE_POOR_HIT_PCT = 40.0
    const val HIGH_SCORE = 3
    const val LOW_SCORE = 0

    private val LUNCH_FROM: LocalTime = LocalTime.of(11, 30)
    private val LUNCH_TO: LocalTime = LocalTime.of(13, 30)

    fun read(
        analysis: Analysis?,
        history: HistoryRead?,
        timeline: Timeline?,
        levels: Levels?,
        config: DeskConfig,
        rails: Risk.Rails?,
        evidence: SetupStats?,
        market: MarketContext?,
        price: Double?,
        priceTs: Long?,
        now: Long,
        sessionDate: LocalDate?
    ): Verdict? {
        if (analysis == null || price == null || priceTs == null || price.isNaN() || price <= 0.0) return null
        return try {
            decide(analysis, history, timeline, levels, config, rails, evidence, market, price, priceTs, now, sessionDate)
        } catch (_: Exception) {
            null
        }
    }

    // ---- the decision ---------------------------------------------------------

    private fun decide(
        a: Analysis, h: HistoryRead?, tl: Timeline?, lv: Levels?, cfg: DeskConfig, rails: Risk.Rails?,
        ev: SetupStats?, mkt: MarketContext?, price: Double, priceTs: Long, now: Long, date: LocalDate?
    ): Verdict {
        val t = Sessions.timeOf(now)
        val reasons = Reasons(a, h, mkt, ev)
        val basis = basis(a, tl, ev, priceTs)

        // 1. An open trade is managed before anything else.
        val trade = tl?.open
        if (trade != null) return manage(trade, a, lv, cfg, price, priceTs, now, t, reasons, basis)

        // 2. The desk's own rails.
        if (rails != null && rails.standAside) {
            val reason = rails.reason ?: "desk rules"
            return Verdict(
                Action.STAND_ASIDE, Confidence.HIGH, "Stand aside — $reason",
                listOf("Desk: $reason") + reasons.all(), listOf("The rails reset with the next session"),
                null, null, price, priceTs, basis
            )
        }

        // 3. Before the open, and after the close.
        val closed = date != null && now >= Sessions.regularEnd(date)
        if (closed) {
            return Verdict(
                Action.STAND_ASIDE, Confidence.HIGH, "Session closed — the read stands until the next session prints",
                reasons.all(), listOf("Next regular session opens 9:30 ET"), null, null, price, priceTs, basis
            )
        }
        if (a.seriesTs == null) return preMarket(a, cfg, price, priceTs, reasons, basis)

        // 4. An armed plan is an order to rest — unless the clock or the read says otherwise.
        val plan = tl?.armed?.firstOrNull()
        if (plan != null) return armed(plan, a, lv, cfg, ev, price, priceTs, now, t, reasons, basis)

        // 5. Nothing armed: the clock, then the read, then what has to change.
        if (!t.isBefore(cfg.noEntriesAfter)) {
            return Verdict(
                Action.STAND_ASIDE, Confidence.HIGH, "No new entries after ${cfg.noEntriesAfter} · flat by ${cfg.flatBy}",
                reasons.all(), listOf("Next regular session opens 9:30 ET"), null, null, price, priceTs, basis
            )
        }
        if (cfg.avoidLunch && !t.isBefore(LUNCH_FROM) && t.isBefore(LUNCH_TO)) {
            return Verdict(
                Action.STAND_ASIDE, Confidence.HIGH, "Lunch — entries paused until 13:30",
                reasons.all(), listOf("Plans arm again from the first 5-minute close after 13:30"), null, null, price, priceTs, basis
            )
        }
        if (a.bias == Bias.DEFENSIVE) {
            val against = a.findings.filter { it.tone == Tone.AGAINST }.map { it.short }
            return Verdict(
                Action.STAND_ASIDE, confidence(a, h, mkt, null), "Stand aside — Against: ${against.joinToString(", ")}",
                reasons.all(), mustChange(a, lv, cfg), null, null, price, priceTs, basis
            )
        }
        return waiting(a, lv, cfg, price, priceTs, reasons, basis, h, mkt)
    }

    // ---- an open trade -----------------------------------------------------------

    private fun manage(
        tr: Trade, a: Analysis, lv: Levels?, cfg: DeskConfig, price: Double, priceTs: Long, now: Long, t: LocalTime,
        reasons: Reasons, basis: String
    ): Verdict {
        val r = tr.openR(price)
        val fromEntry = (price / tr.entry - 1.0) * 100.0
        val tag = "${tr.kind.short} trade since ${Num.time(tr.entryTs)} · in ${Num.price(tr.entry)} · ${tr.shares} sh"
        if (price <= tr.stop) {
            val why = listOf("Print ${Num.price(price)} at or under the stop ${Num.price(tr.stop)} — the engine sells here", tag) + reasons.all()
            return Verdict(
                Action.SELL, Confidence.HIGH,
                "Sell now — print ${Num.price(price)} under the stop ${Num.price(tr.stop)} (${Num.signedPct(fromEntry)} from entry, ${Num.r(r)})",
                why, listOf("Sell the ${tr.shares} shares at the market · log the fill in the journal"), null, sellPlan(tr, lv, cfg, price), price, priceTs, basis
            )
        }
        if (price >= tr.target) {
            val why = listOf("Print ${Num.price(price)} at or over the target ${Num.price(tr.target)} — ${Num.r(r)} on the table", tag) + reasons.all()
            return Verdict(
                Action.TAKE_PROFIT, Confidence.HIGH,
                "Take profit — print ${Num.price(price)} at the target ${Num.price(tr.target)} (${Num.r(r)})",
                why, listOf("Sell the ${tr.shares} shares at the market · log the fill in the journal"), null, sellPlan(tr, lv, cfg, price), price, priceTs, basis
            )
        }
        val vwap = lv?.vwap
        if (cfg.exitOnVwapLoss && vwap != null && lv.last < vwap) {
            val why = listOf("Last 5-minute close ${Num.price(lv.last)} under VWAP ${Num.price(vwap)} — the engine's VWAP-loss exit", tag) + reasons.all()
            return Verdict(
                Action.SELL, Confidence.HIGH,
                "Sell now — 5-minute close ${Num.price(lv.last)} under VWAP ${Num.price(vwap)} (${Num.r(r)})",
                why, listOf("Sell the ${tr.shares} shares at the market · log the fill in the journal"), null, sellPlan(tr, lv, cfg, price), price, priceTs, basis
            )
        }
        if (!t.isBefore(cfg.flatBy)) {
            val why = listOf("${Num.time(now)} is past the desk's flat-by ${cfg.flatBy} — no positions into the close", tag) + reasons.all()
            return Verdict(
                Action.SELL, Confidence.HIGH,
                "Sell now — flat by ${cfg.flatBy} (${Num.r(r)})",
                why, listOf("Sell the ${tr.shares} shares at the market · log the fill in the journal"), null, sellPlan(tr, lv, cfg, price), price, priceTs, basis
            )
        }
        val sell = sellPlan(tr, lv, cfg, price)
        val stopWord = when {
            tr.stop > tr.entry -> "trail ${Num.price(tr.stop)}"
            tr.stop == tr.entry -> "breakeven ${Num.price(tr.stop)}"
            else -> "stop ${Num.price(tr.stop)}"
        }
        val why = listOf("In the $tag · ${Num.r(r)} at ${Num.price(price)} · best ${Num.r(tr.mfeR)} · worst ${Num.r(tr.maeR)}") + reasons.all()
        return Verdict(
            Action.HOLD, confidence(a, reasons.history, reasons.market, reasons.evidence),
            "Hold · ${Num.r(r)} · $stopWord · target ${Num.price(tr.target)} · flat by ${cfg.flatBy}",
            why, exitsInWords(sell, tr), null, sell, price, priceTs, basis
        )
    }

    private fun sellPlan(tr: Trade, lv: Levels?, cfg: DeskConfig, price: Double): SellPlan {
        val partial = cfg.partialAtR?.let { if (tr.partialPrice == null) tr.entry + it * tr.risk else null }
        val breakeven = if (tr.stop < tr.entry) tr.entry + cfg.breakevenAtR * tr.risk else null
        return SellPlan(
            stop = tr.stop,
            stopPct = (tr.stop / price - 1.0) * 100.0,
            target = tr.target,
            partialAt = partial,
            breakevenAt = breakeven,
            trail = trailText(cfg),
            vwapExit = if (cfg.exitOnVwapLoss) lv?.vwap else null,
            flatBy = cfg.flatBy
        )
    }

    private fun exitsInWords(s: SellPlan, tr: Trade?): List<String> {
        val out = ArrayList<String>()
        out.add("Sell if the print touches the stop ${Num.price(s.stop)} (${Num.signedPct(s.stopPct)})")
        out.add("Sell at the target ${Num.price(s.target)}" + (tr?.let { " (${Num.r(Risk.r(it.entry, it.initialStop, s.target))})" } ?: ""))
        s.partialAt?.let { out.add("Half off at ${Num.price(it)}, then the stop moves to entry") }
        s.breakevenAt?.let { out.add("Stop moves to entry once the print closes over ${Num.price(it)}") }
        out.add(s.trail)
        s.vwapExit?.let { out.add("Sell on a 5-minute close under VWAP ${Num.price(it)}") }
        out.add("Flat by ${s.flatBy} whatever the print")
        return out
    }

    private fun trailText(cfg: DeskConfig): String {
        val be = one(cfg.breakevenAtR)
        return when (cfg.trailStyle) {
            TrailStyle.ATR -> "Once +${be}R, trail ${one(cfg.trailAtrMult)}× ATR under the highest close"
            TrailStyle.EMA9 -> "Once +${be}R, sell on a 5-minute close under the 9 EMA"
            TrailStyle.NONE -> "Stop to breakeven at +${be}R, then only the target or the stop"
        }
    }

    // ---- an armed plan -----------------------------------------------------------

    private fun armed(
        p: Plan, a: Analysis, lv: Levels?, cfg: DeskConfig, ev: SetupStats?, price: Double, priceTs: Long, now: Long, t: LocalTime,
        reasons: Reasons, basis: String
    ): Verdict {
        val planLine = "${p.kind.short} armed ${Num.time(p.armedTs)}: ${p.reason}"
        if (!t.isBefore(cfg.noEntriesAfter)) {
            return Verdict(
                Action.STAND_ASIDE, Confidence.HIGH, "No new entries after ${cfg.noEntriesAfter} · flat by ${cfg.flatBy}",
                listOf(planLine) + reasons.all(), listOf("The ${p.kind.short} plan is not to be taken this late"), null, null, price, priceTs, basis
            )
        }
        if (cfg.avoidLunch && !t.isBefore(LUNCH_FROM) && t.isBefore(LUNCH_TO)) {
            return Verdict(
                Action.STAND_ASIDE, Confidence.HIGH, "Lunch — entries paused until 13:30",
                listOf(planLine) + reasons.all(), listOf("The ${p.kind.short} plan is not to be taken during lunch"), null, null, price, priceTs, basis
            )
        }
        val sizing = Risk.size(cfg, p.trigger, p.stop)
        if (sizing.shares <= 0) {
            return Verdict(
                Action.WAIT, Confidence.LOW, "Plan armed but cannot be sized — ${sizing.note ?: "stop too wide for the risk budget"}",
                listOf(planLine) + reasons.all(),
                listOf("Risk budget ${Num.money(cfg.riskDollars)} · stop ${Num.price(p.stop)} is ${Num.pct(p.riskPct)} under the ${Num.price(p.trigger)} trigger"),
                null, null, price, priceTs, basis
            )
        }
        if (now > p.expiresTs) {
            return Verdict(
                Action.WAIT, Confidence.LOW, "${p.kind.short} plan window closed at ${Num.time(p.expiresTs)} — waits for the next bar to expire it",
                listOf(planLine) + reasons.all(), listOf("A new plan arms at a later 5-minute close when its conditions return"), null, null, price, priceTs, basis
            )
        }

        val overPct = (price / p.trigger - 1.0) * 100.0
        val atr = lv?.atr?.takeIf { it > 0.0 }
        val reach = if (atr != null) EXTENDED_ATR_MULT * atr else p.trigger * EXTENDED_FALLBACK_PCT / 100.0
        val buy = BuyPlan(
            kind = p.kind, entry = p.trigger,
            entryText = if (price < p.trigger)
                "Buy stop at ${Num.price(p.trigger)} (the ${p.kind.short} trigger, ${Num.signedPct(-overPct)} over the print)"
            else "Buy at the market — print ${Num.price(price)} through the ${Num.price(p.trigger)} trigger (${Num.signedPct(overPct)})",
            stop = p.stop, target = p.target,
            shares = sizing.shares, cost = sizing.cost, riskDollars = sizing.riskDollars,
            rewardRisk = p.rewardRisk, riskPct = p.riskPct, expiresTs = p.expiresTs, sizingNote = sizing.note
        )
        val sell = SellPlan(
            stop = p.stop, stopPct = (p.stop / p.trigger - 1.0) * 100.0, target = p.target,
            partialAt = cfg.partialAtR?.let { p.trigger + it * p.risk },
            breakevenAt = p.trigger + cfg.breakevenAtR * p.risk,
            trail = trailText(cfg),
            vwapExit = if (cfg.exitOnVwapLoss) lv?.vwap else null,
            flatBy = cfg.flatBy
        )
        val order = "stop ${Num.price(p.stop)} (${Num.signedPct(sell.stopPct)}) · target ${Num.price(p.target)} (${one(p.rewardRisk)}R) · ${sizing.shares} sh · risk ${Num.money(sizing.riskDollars)}"
        val conf = confidence(a, reasons.history, reasons.market, ev)
        val why = listOf(planLine) + reasons.all()
        val cautions = p.cautions.map { "Caution: $it" }
        val flips = listOfNotNull(
            "The plan dies on a 5-minute close under ${Num.price(p.stop)} · expires ${Num.time(p.expiresTs)}",
            sizing.note?.let { "Size: $it" }
        )

        val extended = price > p.trigger + reach
        val chase = price > p.trigger * (1.0 + TradeMachine.MAX_CHASE_PCT / 100.0)
        return when {
            extended -> {
                val ext = if (atr != null) "${one((price - p.trigger) / atr)} ATR" else Num.pct(overPct)
                val pullTo = listOfNotNull(lv?.vwap?.let { "VWAP ${Num.price(it)}" }, lv?.ema9?.let { "9 EMA ${Num.price(it)}" }).joinToString(" or ").ifEmpty { "the trigger" }
                Verdict(
                    Action.WAIT, conf,
                    "Extended — print ${Num.price(price)} is $ext past the ${Num.price(p.trigger)} trigger · wait for a pullback toward $pullTo or a new plan",
                    why, listOf("A print back within ${if (atr != null) "${one(EXTENDED_ATR_MULT)} ATR" else Num.pct(EXTENDED_FALLBACK_PCT)} of the trigger, or a fresh plan at a later close") + cautions + flips,
                    buy, sell, price, priceTs, basis
                )
            }
            a.bias == Bias.DEFENSIVE -> {
                val against = a.findings.filter { it.tone == Tone.AGAINST }.map { it.short }
                Verdict(
                    Action.WAIT, conf,
                    "${p.kind.short} plan armed at ${Num.price(p.trigger)}, but the read is defensive — Against: ${against.joinToString(", ")}",
                    why, listOf("Take it only through the trigger on volume; the plan is shown for the override") + mustChange(a, lv, cfg) + cautions + flips,
                    buy, sell, price, priceTs, basis
                )
            }
            price < p.trigger -> Verdict(
                Action.BUY_STOP, conf,
                "Rest a buy stop at ${Num.price(p.trigger)} (${Num.signedPct(-overPct)} over the print) · $order",
                why, cautions + flips + exitsInWords(sell, null), buy, sell, price, priceTs, basis
            )
            else -> Verdict(
                Action.BUY, conf,
                "Buy at the market — ${Num.price(price)} is through the ${Num.price(p.trigger)} trigger (${Num.signedPct(overPct)}) · $order",
                why,
                (if (chase) listOf("Caution: ${Num.pct(overPct)} over the trigger, past the engine's ${Num.pct(TradeMachine.MAX_CHASE_PCT)} chase limit — the replay counts this fill as missed") else emptyList()) +
                    cautions + flips + exitsInWords(sell, null),
                buy, sell, price, priceTs, basis
            )
        }
    }

    // ---- nothing armed -------------------------------------------------------------

    private fun waiting(
        a: Analysis, lv: Levels?, cfg: DeskConfig, price: Double, priceTs: Long, reasons: Reasons, basis: String,
        h: HistoryRead?, mkt: MarketContext?
    ): Verdict {
        val n = a.nearest
        val headline = if (n != null && n.level != null && n.pct != null) {
            val side = if (n.pct >= 0.0) "over" else "under"
            "No plan armed — nearest is ${n.kind.label} $side ${Num.price(n.level)} (${Num.signedPct(n.pct)})"
        } else if (n != null) {
            "No plan armed — nearest is ${n.kind.label}: ${n.status.text}"
        } else "No plan armed — no setup within reach"
        val conditions = ArrayList<String>()
        if (n != null) conditions.add("${n.kind.short}: ${n.status.text}")
        conditions.addAll(mustChange(a, lv, cfg))
        a.flipsOn?.let { conditions.add(it) }
        val why = (if (n != null) listOf("Nearest setup ${n.kind.label} — ${n.status.text}") else emptyList()) + reasons.all()
        return Verdict(Action.WAIT, confidence(a, h, mkt, null), headline, why, conditions.distinct(), null, null, price, priceTs, basis)
    }

    private fun preMarket(a: Analysis, cfg: DeskConfig, price: Double, priceTs: Long, reasons: Reasons, basis: String): Verdict {
        val n = a.nearest
        val conditions = ArrayList<String>()
        conditions.add("Regular session opens 9:30 ET — plans arm on completed 5-minute bars")
        if (n != null && n.kind == SetupKind.GAP_GO && n.level != null) {
            conditions.add("Gap and go: ${n.status.text}")
        } else {
            conditions.add("Under the ${Num.pct(cfg.minGapPct)} gap-and-go minimum — the opening range (${cfg.openingRangeMinutes} min) is the first level")
        }
        a.findings.filter { it.tone == Tone.AGAINST }.forEach { conditions.add("Against: ${it.text}") }
        val headline = if (n != null && n.level != null && n.pct != null)
            "Wait for the open — ${n.kind.label} arms over ${Num.price(n.level)} (${Num.signedPct(n.pct)})"
        else "Wait for the open — levels still forming"
        return Verdict(Action.WAIT, confidence(a, reasons.history, reasons.market, null), headline, reasons.all(), conditions, null, null, price, priceTs, basis)
    }

    /** One line per AGAINST finding, phrased as what has to change. */
    private fun mustChange(a: Analysis, lv: Levels?, cfg: DeskConfig): List<String> = a.findings
        .filter { it.tone == Tone.AGAINST }
        .map { f ->
            when (f.lens) {
                Lens.LOCATION -> lv?.vwap?.let { "Needs a 5-minute close back over VWAP ${Num.price(it)}" } ?: "Needs a 5-minute close back over VWAP"
                Lens.VOLUME -> "Needs RVOL over the ${Num.ratio(cfg.minRelVolume)} gate" + (lv?.relVolume?.let { " (now ${Num.ratio(it)})" } ?: "")
                Lens.TREND -> "Needs the 9 EMA back over the 20" + (if (lv?.ema9 != null && lv.ema20 != null) " (${Num.price(lv.ema9)} vs ${Num.price(lv.ema20)})" else "")
                Lens.DAY -> lv?.prevClose?.let { "Needs a print back over yesterday's close ${Num.price(it)}" } ?: "Needs a green day"
                Lens.RANGE -> "Needs the print out of the lower ${Num.pct(Analyst.WEAK_RANGE_PCT, 0)} of the day's range"
                Lens.MOMENTUM -> "Needs momentum back: ${f.text}"
                Lens.ROOM -> "Needs room: ${f.text}"
                Lens.MARKET -> "Needs SPY and QQQ back over their VWAP, VIX easing"
                Lens.BACKDROP -> "Daily headwind — needs the 20-session average to turn"
                Lens.CLOCK, Lens.DESK -> f.text
            }
        }

    // ---- confidence and reasons --------------------------------------------------

    fun score(a: Analysis?, h: HistoryRead?, mkt: MarketContext?, ev: SetupStats?): Int {
        var s = 0
        when (a?.bias) {
            Bias.CONSTRUCTIVE -> s += BIAS_CONSTRUCTIVE_POINTS
            Bias.DEFENSIVE -> s += BIAS_DEFENSIVE_POINTS
            else -> Unit
        }
        when (h?.backdrop) {
            Backdrop.TAILWIND -> s += BACKDROP_POINTS
            Backdrop.HEADWIND -> s -= BACKDROP_POINTS
            else -> Unit
        }
        when (mkt?.regime) {
            Regime.RISK_ON -> s += REGIME_POINTS
            Regime.RISK_OFF -> s -= REGIME_POINTS
            else -> Unit
        }
        val hit = ev?.hitRatePct
        if (ev != null && hit != null && ev.entries >= EVIDENCE_MIN_ENTRIES) {
            if (hit >= EVIDENCE_GOOD_HIT_PCT) s += EVIDENCE_POINTS
            else if (hit <= EVIDENCE_POOR_HIT_PCT) s -= EVIDENCE_POINTS
        }
        return s
    }

    fun confidence(a: Analysis?, h: HistoryRead?, mkt: MarketContext?, ev: SetupStats?): Confidence {
        val s = score(a, h, mkt, ev)
        return when {
            s >= HIGH_SCORE -> Confidence.HIGH
            s <= LOW_SCORE -> Confidence.LOW
            else -> Confidence.MEDIUM
        }
    }

    /** The measured reasons every verdict carries, in the order they are shown. */
    private class Reasons(val analysis: Analysis, val history: HistoryRead?, val market: MarketContext?, val evidence: SetupStats?) {
        fun all(): List<String> {
            val out = ArrayList<String>(4)
            val a = analysis
            val fors = a.findings.filter { it.tone == Tone.FOR }.map { it.short }
            val against = a.findings.filter { it.tone == Tone.AGAINST }.map { it.short }
            out.add(buildString {
                append("Live read: ${a.bias.label} ${a.forVotes}–${a.againstVotes}")
                if (fors.isNotEmpty()) append(" · For: ${fors.joinToString(", ")}")
                if (against.isNotEmpty()) append(" · Against: ${against.joinToString(", ")}")
            })
            val h = history
            out.add(
                if (h != null) "Backdrop: ${h.backdrop.label} ${h.forVotes}–${h.againstVotes} over ${h.sessions} sessions — ${h.summary}"
                else "Backdrop: no daily history yet"
            )
            val m = market
            out.add(if (m != null) "Market: ${m.regime.label} — ${m.facts.joinToString(" · ")}" else "Market: SPY, QQQ and VIX not read yet")
            val e = evidence
            out.add(
                when {
                    e == null -> "Replay not run yet — run it on the symbol screen for this name's own hit rate"
                    e.entries == 0 -> "Replay: no ${e.kind?.short ?: ""} trades in the last ${e.sessions} sessions".replace("  ", " ")
                    else -> "Replay: ${e.entries} ${e.kind?.short ?: ""} trades · ${Num.pct(e.hitRatePct ?: Double.NaN, 0)} hit · ${Num.r(e.expectancyR ?: Double.NaN)} per trade over ${e.sessions} sessions".replace("  ", " ")
                }
            )
            return out
        }
    }

    private fun basis(a: Analysis, tl: Timeline?, ev: SetupStats?, priceTs: Long): String = buildString {
        append("print ${clock(priceTs)}")
        a.seriesTs?.let { append(" · series to ${Num.time(it)}") } ?: append(" · no session bars yet")
        tl?.open?.let { append(" · ${it.kind.short} trade from ${Num.time(it.entryTs)}") }
        tl?.armed?.firstOrNull()?.let { append(" · ${it.kind.short} plan armed ${Num.time(it.armedTs)}") }
        if (ev != null) append(" · replay ${ev.sessions} sessions")
    }

    private val clockFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm:ss", Locale.US)
    private fun clock(ts: Long): String = Instant.ofEpochSecond(ts).atZone(Sessions.NY).format(clockFmt)
    private fun one(x: Double): String = String.format(Locale.US, "%.1f", x).replace('-', '−')
}

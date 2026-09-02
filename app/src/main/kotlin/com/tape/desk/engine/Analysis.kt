package com.tape.desk.engine

import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs

/** Which way the measured facts lean for a long, right now. */
enum class Bias(val label: String) {
    CONSTRUCTIVE("Constructive"),
    NEUTRAL("Neutral"),
    DEFENSIVE("Defensive"),
    NO_READ("No read")
}

/** How one fact counts in the tally. Notes are shown but never vote. */
enum class Tone { FOR, AGAINST, NOTE }

/** The angles the read is taken from, in the order they are shown. */
enum class Lens(val label: String) {
    DAY("Day"),
    TREND("Trend"),
    LOCATION("Location"),
    RANGE("Range"),
    VOLUME("Volume"),
    MOMENTUM("Momentum"),
    ROOM("Room"),
    BACKDROP("Backdrop"),
    MARKET("Market"),
    CLOCK("Clock"),
    DESK("Desk")
}

/** One measured fact, which way it leans, and the phrase the summary line uses for it. */
data class Finding(val lens: Lens, val tone: Tone, val text: String, val short: String)

/** A reference level and its distance from the print the read was taken at. */
data class LevelMark(val name: String, val price: Double, val pct: Double)

/** The setup whose level sits closest to the print, with the engine's own status text. */
data class NearestSetup(val kind: SetupKind, val status: SetupStatus, val level: Double?, val pct: Double?)

/**
 * The live read of one name: every fact the desk can measure, tallied into a
 * bias, with the levels around the print, the setup nearest to it and the
 * condition that would flip the read. The 30-session backdrop ([HistoryRead])
 * joins as one lens. Rebuilt from scratch every poll; nothing here is
 * remembered between polls, so it can never drift from the data.
 */
data class Analysis(
    val bias: Bias,
    val forVotes: Int,
    val againstVotes: Int,
    val findings: List<Finding>,
    val above: List<LevelMark>,
    val below: List<LevelMark>,
    val nearest: NearestSetup?,
    val flipsOn: String?,
    val summary: String,
    val price: Double,
    val priceTs: Long,
    /** End of the last completed bar the indicator series come from; null before the session prints. */
    val seriesTs: Long?,
    val basis: String
) {
    val score: Int get() = forVotes - againstVotes
}

/**
 * Reads the tape the way a desk analyst would say it out loud, from the same
 * frame the setups read. Every finding is a measured fact with its numbers in
 * the text; the thresholds that turn a fact into a vote are the constants
 * below, and the tally is shown alongside the bias so the arithmetic is never
 * hidden. A missing series is a note, never a vote.
 */
object Analyst {
    private const val TICK = 0.01

    /** Range position that reads as strong (near the high) or weak (near the low). */
    const val STRONG_RANGE_PCT = 70.0
    const val WEAK_RANGE_PCT = 30.0

    /** A new session high inside this many minutes reads as live momentum. */
    const val FRESH_HIGH_MIN = 30

    /** Wilder RSI on the 5-minute bars: above is the playbook's overbought caution, below is weak. */
    const val RSI_OVERBOUGHT = 75.0
    const val RSI_WEAK = 45.0

    /** A print this many ATRs over VWAP is extended — the same limit the setups caution at. */
    const val EXTENDED_ATR = 3.0

    /** A pre-market indication this far under yesterday's close reads as red. */
    const val PRE_RED_PCT = 1.0

    /** Votes one side must lead by before the read leaves neutral. */
    const val BIAS_THRESHOLD = 3

    /** Levels listed on each side of the print. */
    const val LADDER_DEPTH = 3

    /** Two levels closer than this share one rung. */
    private const val SAME_LEVEL_PCT = 0.03

    private val LUNCH_FROM: LocalTime = LocalTime.of(11, 30)
    private val LUNCH_TO: LocalTime = LocalTime.of(13, 30)

    fun read(
        frame: SessionFrame?,
        timeline: Timeline?,
        forming: Bar?,
        price: Double?,
        priceTs: Long?,
        context: MarketContext?,
        rails: Risk.Rails?,
        now: Long,
        /** The 30-session backdrop read, when daily bars were on hand; null reads as a note, never a vote. */
        history: HistoryRead? = null
    ): Analysis? {
        if (frame == null || price == null || priceTs == null || price.isNaN() || price <= 0.0) return null
        return when {
            frame.n > 0 -> session(frame, timeline, forming, price, priceTs, context, rails, now, history)
            frame.pre.isNotEmpty() -> preMarket(frame, price, priceTs, context, rails, now, history)
            else -> null
        }
    }

    // ---- the regular session ----------------------------------------------

    private fun session(
        f: SessionFrame, tl: Timeline?, forming: Bar?, price: Double, priceTs: Long,
        ctx: MarketContext?, rails: Risk.Rails?, now: Long, history: HistoryRead?
    ): Analysis {
        val i = f.n - 1
        val lv = f.levelsAt(i)
        val cfg = f.config
        val closed = now >= Sessions.regularEnd(f.date)
        val hod = maxOf(lv.hod, forming?.high ?: Double.NEGATIVE_INFINITY)
        val lod = minOf(lv.lod, forming?.low ?: Double.POSITIVE_INFINITY)
        val out = ArrayList<Finding>()

        // Day: where the print stands against yesterday's close, with the open as context.
        val pc = f.daily.prevClose
        val openPx = f.open
        if (pc != null && pc > 0.0) {
            val day = (price / pc - 1.0) * 100.0
            val gap = f.gapPct
            val opened = if (gap != null && openPx != null) {
                val state = when {
                    gap > 0.0 && price < pc -> "gap filled"
                    gap > 0.0 && price < openPx -> "fading under the open"
                    gap > 0.0 -> "holding over the open"
                    gap < 0.0 && price > pc -> "red to green"
                    gap < 0.0 && price > openPx -> "lifting off the open"
                    gap < 0.0 -> "sinking under the open"
                    else -> "flat open"
                }
                val size = if (gap >= cfg.minGapPct) " (gap-and-go size)" else ""
                " · opened ${Num.price(openPx)}, ${Num.signedPct(gap)}$size · $state"
            } else ""
            val tone = when { day > 0.0 -> Tone.FOR; day < 0.0 -> Tone.AGAINST; else -> Tone.NOTE }
            val short = when (tone) { Tone.FOR -> "green on the day"; Tone.AGAINST -> "red on the day"; else -> "flat on the day" }
            out.add(Finding(Lens.DAY, tone, "${Num.signedPct(day)} vs yesterday's close ${Num.price(pc)}$opened", short))
        } else {
            out.add(Finding(Lens.DAY, Tone.NOTE, "No previous close to measure the day against", "no prior close"))
        }

        // Trend: the 5-minute EMAs, warmed up on the prior sessions.
        val e9 = lv.ema9
        val e20 = lv.ema20
        if (e9 != null && e20 != null) {
            val up = e9 > e20
            val vs9 = if (price > e9) "print over the 9" else "print under the 9"
            out.add(Finding(
                Lens.TREND, if (up) Tone.FOR else Tone.AGAINST,
                "9 EMA ${Num.price(e9)} ${if (up) "over" else "under"} 20 EMA ${Num.price(e20)} · $vs9",
                if (up) "9 over 20" else "9 under 20"
            ))
        } else {
            out.add(Finding(Lens.TREND, Tone.NOTE, "EMAs still warming up — fewer than 20 five-minute bars of history", "EMAs warming up"))
        }

        // Location: which side of VWAP, and how far in σ.
        val v = lv.vwap?.takeIf { it > 0.0 }
        if (v != null) {
            val pct = abs(price / v - 1.0) * 100.0
            val sigma = lv.vwapSigma
            val z = if (sigma != null && sigma > 0.0) " (${one((price - v) / sigma)}σ)" else ""
            val above = price > v
            out.add(Finding(
                Lens.LOCATION, if (above) Tone.FOR else Tone.AGAINST,
                "${Num.pct(pct)} ${if (above) "over" else "under"} VWAP ${Num.price(v)}$z",
                if (above) "above VWAP" else "under VWAP"
            ))
        } else {
            out.add(Finding(Lens.LOCATION, Tone.NOTE, "No VWAP yet", "no VWAP"))
        }

        // Range: where the print sits in the day's range, forming bar included.
        if (hod > lod) {
            val pos = ((price - lod) / (hod - lod) * 100.0).coerceIn(0.0, 100.0)
            val tone = when { pos >= STRONG_RANGE_PCT -> Tone.FOR; pos <= WEAK_RANGE_PCT -> Tone.AGAINST; else -> Tone.NOTE }
            val short = when (tone) { Tone.FOR -> "near the highs"; Tone.AGAINST -> "near the lows"; else -> "mid-range" }
            out.add(Finding(Lens.RANGE, tone, "At ${Num.pct(pos, 0)} of the day's range ${Num.price(lod)}–${Num.price(hod)}", short))
        }

        // Volume: today against the same minute of prior sessions, and against a whole normal day.
        val rv = lv.relVolume
        val cum = lv.cumVolume + (forming?.volume ?: 0L)
        val share = lv.avgDailyVolume?.takeIf { it > 0.0 }
            ?.let { " · ${Num.pct(cum * 100.0 / it, 0)} of a normal day (${Num.volume(it.toLong())})" } ?: ""
        if (rv != null) {
            val ok = rv >= cfg.minRelVolume
            val gate = if (ok) "" else " · under the ${Num.ratio(cfg.minRelVolume)} gate"
            out.add(Finding(
                Lens.VOLUME, if (ok) Tone.FOR else Tone.AGAINST,
                "RVOL ${Num.ratio(rv)} vs the same minute of prior sessions$share$gate",
                "RVOL ${Num.ratio(rv)}"
            ))
        } else {
            out.add(Finding(
                Lens.VOLUME, Tone.NOTE,
                "${Num.volume(cum)} traded$share · no baseline to compare (needs ${VolumeCurve.MIN_SESSIONS} sessions)",
                "no volume baseline"
            ))
        }

        // Momentum: RSI and how fresh the session high is.
        val rsi = lv.rsi
        var setAt = 0
        for (k in 1..i) if (f.hod[k] > f.hod[k - 1]) setAt = k
        val formingHigh = forming != null && forming.high > f.hod[i]
        val minutesAgo = if (formingHigh) 0 else ((now - f.endTs(setAt)) / 60L).toInt().coerceAtLeast(0)
        val highText = when {
            formingHigh -> "new high ${Num.price(hod)} printing now"
            closed -> "high ${Num.price(hod)} set at ${Num.time(f.bars[setAt].ts)}"
            minutesAgo == 0 -> "high ${Num.price(hod)} set this bar"
            else -> "high ${Num.price(hod)} set ${ago(minutesAgo)} ago"
        }
        val rsiText = if (rsi != null) "RSI ${zero(rsi)}" else "RSI warming up"
        val momentum: Pair<Tone, String> = when {
            rsi != null && rsi > RSI_OVERBOUGHT -> Tone.AGAINST to "RSI ${zero(rsi)} overbought"
            rsi != null && rsi < RSI_WEAK -> Tone.AGAINST to "RSI ${zero(rsi)} weak"
            !closed && minutesAgo <= FRESH_HIGH_MIN -> Tone.FOR to "fresh high"
            else -> Tone.NOTE to "no fresh high"
        }
        out.add(Finding(Lens.MOMENTUM, momentum.first, "$rsiText · $highText", momentum.second))

        // Room: how much of a normal day is already spent, and how far the print is from VWAP in ATRs.
        val dAtr = f.daily.dailyAtr
        val atr = lv.atr
        val room = ArrayList<String>()
        var roomTone = Tone.NOTE
        var roomShort = "room to run"
        if (dAtr != null && dAtr > 0.0) {
            val used = (hod - lod) / dAtr
            room.add("Range ${Num.ratio(used)} of a normal day's ATR (${Num.price(dAtr)})")
            if (used > 1.0) { roomTone = Tone.AGAINST; roomShort = "range spent" }
        }
        if (atr != null && atr > 0.0 && v != null) {
            val ext = (price - v) / atr
            room.add("${one(ext)} ATR from VWAP")
            if (ext > EXTENDED_ATR) { roomTone = Tone.AGAINST; roomShort = "extended from VWAP" }
        }
        if (room.isNotEmpty()) out.add(Finding(Lens.ROOM, roomTone, room.joinToString(" · "), roomShort))

        out.add(backdrop(history))
        out.add(market(ctx))

        // Clock: whether the desk's own windows still allow a new entry.
        val t = Sessions.timeOf(now)
        val phase = Sessions.phase(now)
        when {
            closed -> out.add(Finding(Lens.CLOCK, Tone.NOTE, "Session closed — this is the finished day's read", "session closed"))
            !t.isBefore(cfg.noEntriesAfter) -> out.add(Finding(
                Lens.CLOCK, Tone.AGAINST,
                "${phase.label} · no new entries after ${cfg.noEntriesAfter} · flat by ${cfg.flatBy}", "entries closed"
            ))
            cfg.avoidLunch && !t.isBefore(LUNCH_FROM) && t.isBefore(LUNCH_TO) -> out.add(Finding(
                Lens.CLOCK, Tone.AGAINST, "Lunch — entries paused until 13:30", "lunch pause"
            ))
            else -> out.add(Finding(
                Lens.CLOCK, Tone.NOTE,
                "${phase.label} · entries until ${cfg.noEntriesAfter} · flat by ${cfg.flatBy}", phase.label.lowercase()
            ))
        }

        // Desk: the trader's own state — an open trade, or the rails saying stand aside.
        val trade = tl?.open
        if (trade != null) {
            out.add(Finding(
                Lens.DESK, Tone.NOTE,
                "In the ${trade.kind.short} trade since ${Num.time(trade.entryTs)} · ${Num.r(trade.openR(price))} · stop ${Num.price(trade.stop)} · target ${Num.price(trade.target)}",
                "in the ${trade.kind.short} trade"
            ))
        }
        if (rails != null && rails.standAside) {
            out.add(Finding(Lens.DESK, Tone.AGAINST, "Stand aside — ${rails.reason ?: "desk rules"}", "stand aside"))
        } else if (tl != null && trade == null && tl.entriesTaken >= cfg.maxTradesPerDay) {
            out.add(Finding(Lens.DESK, Tone.AGAINST, "${tl.entriesTaken} of ${cfg.maxTradesPerDay} entries taken — the desk is done for today", "entries used"))
        }

        // Levels around the print.
        val marks = ArrayList<LevelMark>()
        fun mark(name: String, p: Double?) { if (p != null && !p.isNaN() && p > 0.0) marks.add(LevelMark(name, p, pctFrom(p, price))) }
        mark("Y-close", pc); mark("Y-high", f.daily.prevHigh); mark("Y-low", f.daily.prevLow)
        mark("PM high", f.preHigh); mark("PM low", f.preLow)
        mark("Open", openPx)
        mark("OR high", lv.orHigh); mark("OR low", lv.orLow)
        mark("HOD", hod); mark("LOD", lod)
        mark("VWAP", v)
        val sigma = lv.vwapSigma
        if (v != null && sigma != null && sigma > 0.0) {
            mark("VWAP +1σ", v + sigma); mark("VWAP −1σ", v - sigma)
            mark("VWAP +2σ", v + 2 * sigma); mark("VWAP −2σ", v - 2 * sigma)
        }
        mark("9 EMA", e9); mark("20 EMA", e20)
        if (trade != null) { mark("Stop", trade.stop); mark("Target", trade.target) }
        tl?.armed?.firstOrNull()?.let { mark("${it.kind.short} trigger", it.trigger); mark("${it.kind.short} stop", it.stop) }
        val (above, below) = ladder(marks, price)

        val tally = tally(out)
        val seriesTs = f.endTs(i)
        val basis = buildString {
            append("${f.n} completed 5-minute bar${if (f.n == 1) "" else "s"} to ${Num.time(seriesTs)}")
            if (forming != null) append(" · forming bar from ${Num.time(forming.ts)}")
            if (closed) append(" · session closed")
        }
        return Analysis(
            bias = tally.bias, forVotes = tally.fors, againstVotes = tally.against,
            findings = out, above = above, below = below,
            nearest = nearest(f, tl, lv, hod, price),
            flipsOn = flipsOn(f, tl, price, v, closed),
            summary = summary(tally.bias, out),
            price = price, priceTs = priceTs, seriesTs = seriesTs, basis = basis
        )
    }

    // ---- before the open ----------------------------------------------------

    private fun preMarket(
        f: SessionFrame, price: Double, priceTs: Long, ctx: MarketContext?, rails: Risk.Rails?, now: Long, history: HistoryRead?
    ): Analysis {
        val cfg = f.config
        val out = ArrayList<Finding>()
        val pc = f.daily.prevClose?.takeIf { it > 0.0 }
        val gap = pc?.let { (price / it - 1.0) * 100.0 }
        if (gap != null && pc != null) {
            val indicated = "Indicated ${Num.signedPct(gap)} vs yesterday's close ${Num.price(pc)}"
            when {
                gap >= cfg.minGapPct -> out.add(Finding(Lens.DAY, Tone.FOR, "$indicated — gap-and-go size (≥ ${Num.pct(cfg.minGapPct)})", "gap ${Num.signedPct(gap)}"))
                gap <= -PRE_RED_PCT -> out.add(Finding(Lens.DAY, Tone.AGAINST, "$indicated — red pre-market", "indicated ${Num.signedPct(gap)}"))
                else -> out.add(Finding(Lens.DAY, Tone.NOTE, "$indicated — under the ${Num.pct(cfg.minGapPct)} gap-and-go minimum", "gap ${Num.signedPct(gap)}"))
            }
        } else {
            out.add(Finding(Lens.DAY, Tone.NOTE, "No previous close to measure the gap", "no gap read"))
        }

        val ph = f.preHigh
        val pl = f.preLow
        if (ph != null && pl != null && ph > pl) {
            val pos = ((price - pl) / (ph - pl) * 100.0).coerceIn(0.0, 100.0)
            val tone = when { pos >= STRONG_RANGE_PCT -> Tone.FOR; pos <= WEAK_RANGE_PCT -> Tone.AGAINST; else -> Tone.NOTE }
            val short = when (tone) { Tone.FOR -> "near PM highs"; Tone.AGAINST -> "near PM lows"; else -> "mid PM range" }
            out.add(Finding(Lens.RANGE, tone, "At ${Num.pct(pos, 0)} of the pre-market range ${Num.price(pl)}–${Num.price(ph)}", short))
        }

        val yh = f.daily.prevHigh
        val yl = f.daily.prevLow
        if (yh != null && yl != null) {
            when {
                price > yh -> out.add(Finding(Lens.LOCATION, Tone.FOR, "Over yesterday's high ${Num.price(yh)} — clean air above", "over yesterday's high"))
                price < yl -> out.add(Finding(Lens.LOCATION, Tone.AGAINST, "Under yesterday's low ${Num.price(yl)}", "under yesterday's low"))
                else -> out.add(Finding(Lens.LOCATION, Tone.NOTE, "Inside yesterday's range ${Num.price(yl)}–${Num.price(yh)}", "inside yesterday's range"))
            }
        }

        val pv = f.preVolume
        val avg = f.daily.avgDailyVolume?.takeIf { it > 0.0 }
        val share = avg?.let { " · ${Num.pct(pv * 100.0 / it, 0)} of a normal day (${Num.volume(it.toLong())})" } ?: ""
        out.add(Finding(
            Lens.VOLUME, Tone.NOTE,
            "${Num.volume(pv)} traded pre-market since ${Num.time(f.pre.first().ts)}$share · thin prints, no minute baseline",
            "PM volume ${Num.volume(pv)}"
        ))

        out.add(backdrop(history))
        out.add(market(ctx))
        out.add(Finding(Lens.CLOCK, Tone.NOTE, "${Sessions.phase(now).label} · regular session opens 9:30 · levels still forming", "pre-market"))
        if (rails != null && rails.standAside) {
            out.add(Finding(Lens.DESK, Tone.AGAINST, "Stand aside — ${rails.reason ?: "desk rules"}", "stand aside"))
        }

        val marks = ArrayList<LevelMark>()
        fun mark(name: String, p: Double?) { if (p != null && !p.isNaN() && p > 0.0) marks.add(LevelMark(name, p, pctFrom(p, price))) }
        mark("Y-close", pc); mark("Y-high", yh); mark("Y-low", yl)
        mark("PM high", ph); mark("PM low", pl)
        val (above, below) = ladder(marks, price)

        val nearest = if (gap != null && gap >= cfg.minGapPct && ph != null) {
            val level = ph + TICK
            NearestSetup(
                SetupKind.GAP_GO,
                SetupStatus.Waiting(SetupKind.GAP_GO, "Arms at the first 5-minute close: buy over the first bar's high or the pre-market high ${Num.price(ph)}, whichever is higher"),
                level, pctFrom(level, price)
            )
        } else null

        val tally = tally(out)
        return Analysis(
            bias = tally.bias, forVotes = tally.fors, againstVotes = tally.against,
            findings = out, above = above, below = below,
            nearest = nearest,
            flipsOn = "The session read starts at the first 5-minute close after 9:30",
            summary = summary(tally.bias, out),
            price = price, priceTs = priceTs, seriesTs = null,
            basis = "${f.pre.size} pre-market prints ${Num.time(f.pre.first().ts)}–${Num.time(f.pre.last().ts)} · no session bars yet"
        )
    }

    // ---- shared pieces --------------------------------------------------------

    /** The daily backdrop as one lens: a tailwind votes for, a headwind against, anything else is a note. */
    private fun backdrop(h: HistoryRead?): Finding {
        if (h == null) return Finding(Lens.BACKDROP, Tone.NOTE, "No daily history yet — the 30-session backdrop needs daily bars", "no backdrop")
        return when (h.backdrop) {
            Backdrop.TAILWIND -> Finding(Lens.BACKDROP, Tone.FOR, "Tailwind over ${h.sessions} sessions — ${h.summary}", "daily tailwind")
            Backdrop.HEADWIND -> Finding(Lens.BACKDROP, Tone.AGAINST, "Headwind over ${h.sessions} sessions — ${h.summary}", "daily headwind")
            Backdrop.NEUTRAL, Backdrop.NO_READ -> Finding(Lens.BACKDROP, Tone.NOTE, "Neutral backdrop over ${h.sessions} sessions — ${h.summary}", "neutral backdrop")
        }
    }

    private fun market(ctx: MarketContext?): Finding {
        val regime = ctx?.regime ?: Regime.UNKNOWN
        val facts = ctx?.facts?.takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: "SPY, QQQ and VIX not read yet"
        val tone = when (regime) {
            Regime.RISK_ON -> Tone.FOR
            Regime.RISK_OFF -> Tone.AGAINST
            else -> Tone.NOTE
        }
        return Finding(Lens.MARKET, tone, "${regime.label} — $facts", regime.label.lowercase())
    }

    private class Tally(val bias: Bias, val fors: Int, val against: Int)

    private fun tally(findings: List<Finding>): Tally {
        val fors = findings.count { it.tone == Tone.FOR }
        val against = findings.count { it.tone == Tone.AGAINST }
        val bias = when {
            fors + against == 0 -> Bias.NO_READ
            fors - against >= BIAS_THRESHOLD -> Bias.CONSTRUCTIVE
            against - fors >= BIAS_THRESHOLD -> Bias.DEFENSIVE
            else -> Bias.NEUTRAL
        }
        return Tally(bias, fors, against)
    }

    private fun summary(bias: Bias, findings: List<Finding>): String {
        if (bias == Bias.NO_READ) return "Not enough measured facts for a read"
        val fors = findings.filter { it.tone == Tone.FOR }.map { it.short }
        val against = findings.filter { it.tone == Tone.AGAINST }.map { it.short }
        val parts = ArrayList<String>(2)
        if (fors.isNotEmpty()) parts.add("For: ${fors.joinToString(", ")}")
        if (against.isNotEmpty()) parts.add("Against: ${against.joinToString(", ")}")
        return parts.joinToString(" · ")
    }

    private fun ladder(marks: List<LevelMark>, price: Double): Pair<List<LevelMark>, List<LevelMark>> {
        val above = merge(marks.filter { it.price > price }.sortedBy { it.price }).take(LADDER_DEPTH)
        val below = merge(marks.filter { it.price <= price }.sortedByDescending { it.price }).take(LADDER_DEPTH)
        return above to below
    }

    /** Adjacent rungs closer than [SAME_LEVEL_PCT] collapse into one, keeping the first price. */
    private fun merge(sorted: List<LevelMark>): List<LevelMark> {
        val out = ArrayList<LevelMark>(sorted.size)
        for (m in sorted) {
            val last = out.lastOrNull()
            if (last != null && abs(m.price / last.price - 1.0) * 100.0 < SAME_LEVEL_PCT) {
                out[out.lastIndex] = last.copy(name = "${last.name} / ${m.name}")
            } else out.add(m)
        }
        return out
    }

    /**
     * An armed plan is always the nearest setup. Otherwise the waiting or
     * blocked setup whose own level is closest to the print, measured the way
     * that setup measures it.
     */
    private fun nearest(f: SessionFrame, tl: Timeline?, lv: Levels, hod: Double, price: Double): NearestSetup? {
        if (tl == null) return null
        tl.armed.firstOrNull()?.let { p -> return NearestSetup(p.kind, SetupStatus.Armed(p), p.trigger, pctFrom(p.trigger, price)) }
        var best: NearestSetup? = null
        var first: NearestSetup? = null
        for (kind in Setups.PRIORITY) {
            val st = tl.statuses[kind] ?: continue
            if (st is SetupStatus.Done || st is SetupStatus.Armed) continue
            val level: Double? = when (kind) {
                SetupKind.ORB -> f.orHigh?.plus(TICK)
                SetupKind.GAP_GO -> {
                    val gap = f.gapPct
                    if (gap != null && gap >= f.config.minGapPct) maxOf(f.bars[0].high, f.preHigh ?: 0.0) + TICK else null
                }
                SetupKind.HOD_BREAK -> hod + TICK
                SetupKind.RED_TO_GREEN -> f.daily.prevClose?.plus(TICK)
                SetupKind.VWAP_RECLAIM, SetupKind.VWAP_PULLBACK -> lv.vwap
                SetupKind.EMA_PULLBACK -> lv.ema9
            }
            val cand = NearestSetup(kind, st, level, level?.let { pctFrom(it, price) })
            if (first == null) first = cand
            val pct = cand.pct
            val bestPct = best?.pct
            if (pct != null && (bestPct == null || abs(pct) < abs(bestPct))) best = cand
        }
        return best ?: first
    }

    private fun flipsOn(f: SessionFrame, tl: Timeline?, price: Double, vwap: Double?, closed: Boolean): String? {
        val trade = tl?.open
        if (trade != null) {
            val stop = "Stop ${Num.price(trade.stop)} (${Num.pct(abs(trade.stop / price - 1.0) * 100.0)} under the print)"
            return if (f.config.exitOnVwapLoss && vwap != null) "$stop · exit on a 5-minute close under VWAP ${Num.price(vwap)}" else stop
        }
        tl?.armed?.firstOrNull()?.let { p ->
            return "The ${p.kind.short} plan dies on a 5-minute close under ${Num.price(p.stop)} · expires ${Num.time(p.expiresTs)}"
        }
        if (closed) return "Session closed — the read stands until the next session prints"
        if (vwap == null) return null
        val pct = Num.pct(abs(price / vwap - 1.0) * 100.0)
        return if (price > vwap) "A 5-minute close under VWAP ${Num.price(vwap)} ($pct below the print)"
        else "A 5-minute close back over VWAP ${Num.price(vwap)} ($pct above the print)"
    }

    private fun pctFrom(level: Double, price: Double): Double = (level / price - 1.0) * 100.0

    /** "12 min", "1 h 54 min" — with the same minus glyph the rest of the desk prints. */
    private fun ago(minutes: Int): String =
        if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"

    private fun one(x: Double): String = String.format(Locale.US, "%.1f", x).replace('-', '−')
    private fun zero(x: Double): String = String.format(Locale.US, "%.0f", x).replace('-', '−')
}

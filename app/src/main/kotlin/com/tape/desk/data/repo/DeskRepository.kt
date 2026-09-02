package com.tape.desk.data.repo

import com.tape.desk.data.db.SignalDao
import com.tape.desk.data.db.SignalEntity
import com.tape.desk.engine.Analysis
import com.tape.desk.engine.Analyst
import com.tape.desk.engine.Backtester
import com.tape.desk.engine.Bar
import com.tape.desk.engine.Bars
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.HistoryAnalyst
import com.tape.desk.engine.HistoryFrame
import com.tape.desk.engine.HistoryRead
import com.tape.desk.engine.IndexRead
import com.tape.desk.engine.Levels
import com.tape.desk.engine.MarketContext
import com.tape.desk.engine.MarketContextEngine
import com.tape.desk.engine.Playbook
import com.tape.desk.engine.Verdict
import com.tape.desk.engine.Phase
import com.tape.desk.engine.Regime
import com.tape.desk.engine.Risk
import com.tape.desk.engine.SessionFrame
import com.tape.desk.engine.Sessions
import com.tape.desk.engine.Signal
import com.tape.desk.engine.SignalType
import com.tape.desk.engine.Timeline
import com.tape.desk.engine.TradeMachine
import com.tape.desk.engine.VolumeCurve
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Everything the desk knows about one symbol after a poll. */
data class SymbolRead(
    val symbol: String,
    val name: String,
    val sessionDate: LocalDate?,
    val price: Double?,
    val priceTs: Long?,
    val prevClose: Double?,
    val pre1m: List<Bar>,
    val regular1m: List<Bar>,
    val completed5m: List<Bar>,
    val forming: Bar?,
    val frame: SessionFrame?,
    val timeline: Timeline?,
    val levels: Levels?,
    val feed: FeedStatus,
    val fetchedAt: Long,
    val historyStatus: FeedStatus,
    val historySessions: Int,
    val error: String?,
    /** The live read of this name, taken after the market context was known. */
    val analysis: Analysis? = null,
    /** The daily backdrop: the last 30 sessions with today's bar live from the intraday prints. */
    val history: HistoryFrame? = null,
    val historyRead: HistoryRead? = null,
    /** The last five sessions' regular 5-minute bars, oldest first, today last (completed bars plus the forming one). */
    val recentSessions: List<Pair<LocalDate, List<Bar>>> = emptyList(),
    /** What the playbook says to do at this print: buy, sell, hold, wait or stand aside, with the order fully specified. */
    val verdict: Verdict? = null
) {
    val dayPct: Double? get() {
        val p = price ?: return null
        val pc = prevClose ?: return null
        return if (pc > 0.0) (p / pc - 1.0) * 100.0 else null
    }

    /** Unrealized R of the open trade at the latest print. */
    val openR: Double? get() {
        val t = timeline?.open ?: return null
        val p = price ?: return null
        return t.openR(p)
    }

    val hasData: Boolean get() = frame != null && frame.n > 0

    companion object {
        fun empty(symbol: String, name: String, error: String?): SymbolRead = SymbolRead(
            symbol, name, null, null, null, null, emptyList(), emptyList(), emptyList(), null,
            null, null, null, FeedStatus.FAILED, 0L, FeedStatus.FAILED, 0, error
        )
    }
}

data class DeskState(
    val date: LocalDate,
    val phase: Phase,
    val reads: List<SymbolRead>,
    val context: MarketContext?,
    val rails: Risk.Rails,
    val lastPollTs: Long,
    val polling: Boolean,
    val rateLimited: Boolean,
    val pollCount: Int,
    /** SPY's return over the last 30 sessions — the benchmark every name's backdrop is read against; null when SPY's daily bars are missing. */
    val benchmarkReturnPct: Double? = null
) {
    companion object {
        fun initial(config: DeskConfig): DeskState = DeskState(
            Sessions.todayNy(), Sessions.phase(Sessions.nowTs()), emptyList(), null,
            Risk.Rails(0, 0.0, config.maxTradesPerDay, config.dailyLossLimitR), 0L, false, false, 0
        )
    }
}

/**
 * The live runner: polls every watched name, rebuilds its session frame,
 * runs the trade machine and persists whatever new signals appeared. Both
 * the foreground service and the screens call [refreshAll]; one poll at a
 * time is ever in flight.
 */
class DeskRepository(
    private val market: MarketRepository,
    private val settings: SettingsRepository,
    private val watch: WatchRepository,
    private val signals: SignalDao,
    private val journal: JournalRepository,
    private val backtest: BacktestRepository?,
    private val notify: (symbol: String, signal: Signal) -> Unit
) {
    companion object {
        private const val PARALLEL = 4
        private const val FRESH_SIGNAL_S = 600L
        private const val PRIOR_WARMUP_SESSIONS = 3
        private const val VOLUME_CURVE_SESSIONS = 20
    }

    private val _state = MutableStateFlow(DeskState.initial(settings.config.value))
    val state: StateFlow<DeskState> = _state
    private val lock = Mutex()
    private val gate = Semaphore(PARALLEL)

    suspend fun refreshAll(): DeskState {
        if (lock.isLocked) {
            // A poll is already running; wait for it and hand back its result.
            lock.withLock { }
            return _state.value
        }
        return lock.withLock {
            _state.value = _state.value.copy(polling = true)
            val config = settings.config.value
            val symbols = watch.all()
            val now = Sessions.nowTs()
            val bench = runCatching { benchmarkReturn() }.getOrNull()
            val reads = coroutineScope {
                symbols.map { w -> async { gate.withPermit { readSymbol(w.symbol, w.name, config, now) } } }.awaitAll()
            }
            val context = runCatching { readContext() }.getOrNull()
            val rails = journal.railsForToday(config)
            val readAt = Sessions.nowTs()
            val analysed = reads.map { analyse(it, context, rails, readAt, bench, config) }
            val date = reads.firstNotNullOfOrNull { it.sessionDate } ?: Sessions.lastWeekday(Sessions.todayNy())
            val rateLimited = now - market.lastRateLimitTs < 120L
            val next = DeskState(
                date = date,
                phase = Sessions.phase(Sessions.nowTs()),
                reads = analysed,
                context = context,
                rails = rails,
                lastPollTs = Sessions.nowTs(),
                polling = false,
                rateLimited = rateLimited,
                pollCount = _state.value.pollCount + 1,
                benchmarkReturnPct = bench
            )
            _state.value = next
            next
        }
    }

    /** Re-reads one name and swaps it into the desk state (adds it when it is new). */
    suspend fun refreshOne(symbol: String, name: String = ""): SymbolRead {
        val config = settings.config.value
        val before = _state.value
        val bench = before.benchmarkReturnPct ?: runCatching { benchmarkReturn() }.getOrNull()
        val read = readSymbol(symbol, name.ifBlank { before.reads.firstOrNull { it.symbol == symbol }?.name ?: "" }, config, Sessions.nowTs())
            .let { analyse(it, before.context, before.rails, Sessions.nowTs(), bench, config) }
        val cur = _state.value
        val reads = if (cur.reads.any { it.symbol == symbol }) cur.reads.map { if (it.symbol == symbol) read else it } else cur.reads + read
        _state.value = cur.copy(
            reads = reads, date = read.sessionDate ?: cur.date, phase = Sessions.phase(Sessions.nowTs()),
            benchmarkReturnPct = cur.benchmarkReturnPct ?: bench
        )
        return read
    }

    /**
     * The reads of one name from everything the poll measured: the 30-session
     * backdrop first (against the benchmark), then the live read with that
     * backdrop as one of its lenses, then the playbook's verdict from both —
     * with the replay's numbers for the plan's setup when a replay has run.
     * Never throws; a failure reads as "no read".
     */
    private fun analyse(r: SymbolRead, context: MarketContext?, rails: Risk.Rails, now: Long, benchmark: Double?, config: DeskConfig): SymbolRead {
        val hr = runCatching { HistoryAnalyst.read(r.history, benchmark) }.getOrNull()
        val a = runCatching { Analyst.read(r.frame, r.timeline, r.forming, r.price, r.priceTs, context, rails, now, hr) }.getOrNull()
        val v = runCatching {
            val kind = r.timeline?.open?.kind ?: r.timeline?.armed?.firstOrNull()?.kind ?: a?.nearest?.kind
            val evidence = kind?.let { k -> backtest?.cached(r.symbol, config)?.perSetup?.get(k) }
            Playbook.read(a, hr, r.timeline, r.levels, config, rails, evidence, context, r.price, r.priceTs, now, r.sessionDate)
        }.getOrNull()
        return r.copy(analysis = a, historyRead = hr, verdict = v)
    }

    /** SPY's 30-session return from its daily bars; null when they are missing or the window has no base close. */
    private suspend fun benchmarkReturn(): Double? {
        val daily = market.daily("SPY").data
        if (daily.isEmpty()) return null
        return HistoryFrame(daily).returnPct.takeUnless { it.isNaN() }
    }

    /** One symbol, fully read. Never throws; failures are reported in the read. */
    suspend fun readSymbol(symbol: String, name: String, config: DeskConfig, now: Long): SymbolRead {
        return try {
            withContext(Dispatchers.Default) { readSymbolInner(symbol, name, config, now) }
        } catch (e: Exception) {
            SymbolRead.empty(symbol, name, e.message ?: "Read failed")
        }
    }

    private suspend fun readSymbolInner(symbol: String, name: String, config: DeskConfig, now: Long): SymbolRead {
        val todayFeed = market.today(symbol)
        val histFeed = market.history5m(symbol)
        val dailyFeed = market.daily(symbol)
        val chart = todayFeed.data

        // History sessions, cut by New York date.
        val histDays = Sessions.splitByDate(histFeed.data.sortedBy { it.ts })
            .map { (d, list) -> Sessions.cutDay(d, list) }
            .filter { !Sessions.isWeekend(it.date) }

        // Which session are we reading? The one the latest bars belong to.
        val sessionDate: LocalDate? = chart?.bars?.lastOrNull()?.let { Sessions.dateOf(it.ts) }
            ?: chart?.meta?.periods?.let { Sessions.dateOf(it.regularStart) }
            ?: histDays.lastOrNull()?.date
        if (sessionDate == null) {
            return SymbolRead.empty(symbol, name, if (chart == null) "No prints from Yahoo" else "No session found")
        }

        val regStart = Sessions.regularStart(sessionDate)
        val regEnd = Sessions.regularEnd(sessionDate)
        val todayBars = chart?.bars?.filter { Sessions.dateOf(it.ts) == sessionDate } ?: emptyList()
        var pre1m = todayBars.filter { it.ts < regStart }
        var regular1m = todayBars.filter { it.ts >= regStart && it.ts < regEnd }

        // Fall back to the history's own 5-minute prints for the day when the live read failed.
        val histToday = histDays.firstOrNull { it.date == sessionDate }
        var completed5m: List<Bar>
        var forming: Bar?
        if (regular1m.isNotEmpty()) {
            // Yahoo revises the in-progress minute for its first seconds (its "open"
            // can move by half a percent), so the forming 5-minute bar is built from
            // completed minutes only. Fills read at most one minute late, never twice.
            val settled = regular1m.filter { it.ts + Bars.ONE_MIN <= now }
            val agg = Bars.aggregate(settled, Bars.FIVE_MIN)
            val split = Bars.splitForming(agg, Bars.FIVE_MIN, now)
            completed5m = split.first; forming = split.second
        } else if (histToday != null) {
            val split = Bars.splitForming(histToday.regular, Bars.FIVE_MIN, now)
            completed5m = split.first; forming = split.second
            if (pre1m.isEmpty()) pre1m = histToday.pre
        } else {
            completed5m = emptyList(); forming = null
        }

        val priorDays = histDays.filter { it.date < sessionDate && it.regular.isNotEmpty() }
        val curve = VolumeCurve.build(priorDays.takeLast(VOLUME_CURVE_SESSIONS).map { it.regular })
        val prior = priorDays.takeLast(PRIOR_WARMUP_SESSIONS).flatMap { it.regular }
        val dailyByDate = dailyFeed.data.filter { it.isValid }.associateBy { Sessions.dateOf(it.ts) }.toSortedMap()
        val idx = histDays.indexOfFirst { it.date == sessionDate }.let { if (it < 0) histDays.size else it }
        val ctx = Backtester.dailyContext(sessionDate, dailyByDate, histDays, idx).let { c ->
            // Without daily bars, fall back to the chart meta — minding that before the
            // open Yahoo's "regular market price" is still yesterday's close.
            val fallback = metaPreviousClose(chart, regStart, now)
            if (c.prevClose == null && fallback != null) c.copy(prevClose = fallback) else c
        }

        val frame = SessionFrame(sessionDate, completed5m, pre1m, ctx, config, prior, curve)
        val timeline = TradeMachine(config).run(frame, forming, config.maxTradesPerDay)
        persistSignals(symbol, sessionDate, timeline, now)

        val lastPrint = regular1m.lastOrNull() ?: pre1m.lastOrNull()
        val metaPrice = chart?.meta?.price
        val metaTs = chart?.meta?.priceTs ?: 0L
        val price: Double?
        val priceTs: Long?
        if (lastPrint != null && lastPrint.ts + 60L >= metaTs) { price = lastPrint.close; priceTs = lastPrint.ts }
        else { price = metaPrice ?: lastPrint?.close; priceTs = if (metaPrice != null) metaTs else lastPrint?.ts }

        // The daily backdrop: Yahoo's daily bars (or, without them, days built from
        // the 5-minute history), with today's bar live from the session's prints.
        val regularToday = regular1m.ifEmpty { histToday?.regular ?: emptyList() }
        val liveBar = HistoryFrame.liveBar(sessionDate, regularToday, price)
        val dailyBars = dailyFeed.data.ifEmpty { HistoryFrame.dailyFromSessions(histDays) }
        val history = HistoryFrame(dailyBars, HistoryFrame.DEFAULT_WINDOW, liveBar, sessionDate, config.minGapPct).takeUnless { it.isEmpty }
        val todayBars5m = completed5m + listOfNotNull(forming)
        val recentSessions = priorDays.takeLast(4).map { it.date to it.regular } +
            (if (todayBars5m.isNotEmpty()) listOf(sessionDate to todayBars5m) else emptyList())

        val levels = if (frame.n > 0) frame.levelsAt(frame.n - 1) else null
        val error = when {
            chart == null && histToday == null -> "No prints from Yahoo"
            chart == null -> "Live read failed — showing the last stored 5-minute bars"
            curve == null -> "Fewer than ${VolumeCurve.MIN_SESSIONS} sessions of history — volume gates cannot be measured"
            else -> null
        }
        return SymbolRead(
            symbol = symbol, name = name, sessionDate = sessionDate,
            price = price, priceTs = priceTs,
            prevClose = ctx.prevClose,
            pre1m = pre1m, regular1m = regular1m, completed5m = completed5m, forming = forming,
            frame = frame, timeline = timeline, levels = levels,
            feed = todayFeed.status, fetchedAt = todayFeed.fetchedAt,
            historyStatus = histFeed.status, historySessions = priorDays.size,
            error = error,
            history = history,
            recentSessions = recentSessions
        )
    }

    /**
     * Mirrors the recomputed timeline into the signal log. A signal is keyed
     * by type, setup and bar — not price — so a revised print updates the row
     * silently; a signal the corrected data no longer produces is removed;
     * only a genuinely new signal is posted.
     */
    private suspend fun persistSignals(symbol: String, date: LocalDate, tl: Timeline, now: Long) {
        val dayKey = date.toString()
        val existing = signals.forSymbolDay(symbol, dayKey).associateBy { it.key }
        val current = tl.signals.associateBy { "$symbol:$dayKey:${it.key}" }
        val gone = existing.keys.filter { it !in current }
        if (gone.isNotEmpty()) signals.deleteKeys(gone)
        for ((key, s) in current) {
            val row = existing[key] ?: continue
            if (row.price != s.price || row.text != s.text) signals.revise(key, s.price, s.text)
        }
        val fresh = current.filter { it.key !in existing }
        if (fresh.isEmpty()) return
        val prefs = settings.prefs.value
        val rows = fresh.map { (key, s) ->
            val recent = now - s.ts <= FRESH_SIGNAL_S
            val wanted = when (s.type) {
                SignalType.ARMED, SignalType.UPDATED -> prefs.notifyArmed
                SignalType.ENTRY, SignalType.MISSED -> prefs.notifyEntries
                SignalType.EXIT, SignalType.PARTIAL -> prefs.notifyExits
                SignalType.STOP_MOVED -> prefs.notifyStopMoves
                SignalType.EXPIRED, SignalType.INVALIDATED -> false
            }
            Triple(
                SignalEntity(
                    key = key, symbol = symbol, date = dayKey,
                    type = s.type.name, kind = s.kind.name, ts = s.ts, price = s.price, text = s.text,
                    exitReason = s.exitReason?.name, notified = !(recent && wanted), createdAt = System.currentTimeMillis()
                ), s, recent && wanted
            )
        }
        val inserted = signals.insertAll(rows.map { it.first })
        rows.forEachIndexed { i, (row, s, wanted) ->
            if (wanted && inserted.getOrNull(i) != -1L) {
                notify(symbol, s)
                signals.markNotified(row.key)
            }
        }
    }

    private suspend fun readContext(): MarketContext {
        val (spy, qqq, vix) = coroutineScope {
            val a = async { indexRead("SPY") }
            val b = async { indexRead("QQQ") }
            val c = async { indexRead("^VIX") }
            Triple(a.await(), b.await(), c.await())
        }
        return MarketContextEngine.read(spy, qqq, vix)
    }

    private suspend fun indexRead(symbol: String): IndexRead? {
        val chart = market.today(symbol).data ?: return null
        val now = Sessions.nowTs()
        val date = chart.bars.lastOrNull()?.let { Sessions.dateOf(it.ts) } ?: Sessions.dateOf(now)
        val rs = Sessions.regularStart(date); val re = Sessions.regularEnd(date)
        val regular = chart.bars.filter { it.ts >= rs && it.ts < re }
        val pre = chart.bars.filter { it.ts < rs && Sessions.dateOf(it.ts) == date }
        val lastBar = regular.lastOrNull() ?: pre.lastOrNull()
        val last = lastBar?.close ?: chart.meta.price
        val asOf = lastBar?.ts ?: chart.meta.priceTs
        // Yesterday's official close from daily bars; meta only as a guarded fallback.
        val daily = market.daily(symbol).data
        val prevClose = daily.filter { Sessions.dateOf(it.ts) < date }.lastOrNull()?.close
            ?: metaPreviousClose(chart, rs, now) ?: return null
        return MarketContextEngine.indexRead(symbol, regular, last, prevClose, asOf)
    }

    /**
     * Yahoo's chart meta before the open: `regularMarketPrice` is still the last
     * session's close and `chartPreviousClose` the close before that. After the
     * open, `chartPreviousClose` is yesterday's.
     */
    private fun metaPreviousClose(chart: com.tape.desk.data.remote.Chart?, regularStart: Long, now: Long): Double? {
        val m = chart?.meta ?: return null
        val beforeOpen = now < regularStart || m.priceTs < regularStart
        val v = if (beforeOpen) m.price else m.previousClose
        return v.takeIf { it > 0.0 }
    }

    fun regimeAllowsLongs(): Boolean {
        val cfg = settings.config.value
        if (!cfg.requireMarketRiskOn) return true
        return _state.value.context?.regime == Regime.RISK_ON
    }
}

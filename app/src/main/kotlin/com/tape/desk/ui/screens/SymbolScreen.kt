package com.tape.desk.ui.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tape.desk.TapeApp
import com.tape.desk.core.Fmt
import com.tape.desk.data.db.JournalEntity
import com.tape.desk.data.db.SignalEntity
import com.tape.desk.data.remote.Headline
import com.tape.desk.data.repo.Feed
import com.tape.desk.data.repo.FeedStatus
import com.tape.desk.data.repo.SymbolRead
import com.tape.desk.engine.BacktestResult
import com.tape.desk.engine.Bar
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.HistoryFrame
import com.tape.desk.engine.Indicators
import com.tape.desk.engine.Levels
import com.tape.desk.engine.Plan
import com.tape.desk.engine.Risk
import com.tape.desk.engine.Sessions
import com.tape.desk.engine.SetupKind
import com.tape.desk.engine.SetupStats
import com.tape.desk.engine.SetupStatus
import com.tape.desk.engine.Setups
import com.tape.desk.engine.SignalType
import com.tape.desk.engine.Trade
import com.tape.desk.ui.components.AnalysisBlock
import com.tape.desk.ui.components.CandleChart
import com.tape.desk.ui.components.ChartSeries
import com.tape.desk.ui.components.ChartLevel
import com.tape.desk.ui.components.GhostButton
import com.tape.desk.ui.components.InlineNotice
import com.tape.desk.ui.components.KeyRow
import com.tape.desk.ui.components.PerformanceBlock
import com.tape.desk.ui.components.SessionsTable
import com.tape.desk.ui.components.Segmented
import com.tape.desk.ui.components.NoticeKind
import com.tape.desk.ui.components.PrimaryButton
import com.tape.desk.ui.components.Rule
import com.tape.desk.ui.components.SecondaryButton
import com.tape.desk.ui.components.SectionLabel
import com.tape.desk.ui.components.SessionChart
import com.tape.desk.ui.components.SignedFigure
import com.tape.desk.ui.components.Stat
import com.tape.desk.ui.components.Tag
import com.tape.desk.ui.components.TagStyle
import com.tape.desk.ui.components.Tile
import com.tape.desk.ui.components.VerdictCard
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SymbolViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as TapeApp).container
    val symbol = MutableStateFlow("")
    val config: StateFlow<DeskConfig> = c.settings.config
    val read: StateFlow<SymbolRead?> = combine(c.desk.state, symbol) { s, sym -> s.reads.firstOrNull { it.symbol == sym } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val news = MutableStateFlow<Feed<List<Headline>>?>(null)
    val backtest = MutableStateFlow<Feed<BacktestResult?>?>(null)
    val backtesting = MutableStateFlow(false)
    val refreshing = MutableStateFlow(false)
    val journalOpen: StateFlow<JournalEntity?> = combine(c.journal.observe(), symbol) { list, sym -> list.firstOrNull { it.symbol == sym && it.exit == null } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val signalsToday: StateFlow<List<SignalEntity>> = combine(symbol, c.desk.state.map { it.date }) { sym, date -> sym to date }
        .flatMapLatest { (sym, date) -> c.db.signals().observeDay(date.toString()).map { list -> list.filter { it.symbol == sym } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val onDesk: StateFlow<Boolean> = combine(c.watch.observe(), symbol) { list, sym -> list.any { it.symbol == sym } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun load(sym: String) {
        if (symbol.value == sym) return
        symbol.value = sym
        refresh()
        viewModelScope.launch { news.value = runCatching { c.market.news(sym) }.getOrNull() }
    }

    fun refresh() {
        val sym = symbol.value
        if (sym.isBlank() || refreshing.value) return
        viewModelScope.launch {
            refreshing.value = true
            runCatching { c.desk.refreshOne(sym) }
            refreshing.value = false
        }
    }

    fun runBacktest(force: Boolean = false) {
        val sym = symbol.value
        if (sym.isBlank() || backtesting.value) return
        viewModelScope.launch {
            backtesting.value = true
            backtest.value = runCatching { c.backtest.run(sym, force = force) }.getOrNull()
            backtesting.value = false
        }
    }

    fun addToDesk() { viewModelScope.launch { c.watch.add(symbol.value, read.value?.name ?: ""); runCatching { c.desk.refreshOne(symbol.value) } } }
    fun removeFromDesk() { viewModelScope.launch { c.watch.remove(symbol.value) } }

    fun logTrade(draft: JournalDraft) {
        val e = draft.toEntity(null) ?: return
        viewModelScope.launch {
            val id = c.journal.add(e.symbol, SetupKind.valueOf(e.kind), e.entryTs, e.entry, e.stop, e.target, e.shares, e.note)
            if (e.exit != null) c.journal.close(id, e.exitTs ?: e.entryTs, e.exit, e.exitReason ?: "Manual", e.note)
            runCatching { c.desk.refreshAll() }
        }
    }

    fun updateTrade(draft: JournalDraft, existing: JournalEntity) {
        val e = draft.toEntity(existing) ?: return
        viewModelScope.launch { c.journal.update(e); runCatching { c.desk.refreshAll() } }
    }
}

@Composable
fun SymbolScreen(symbol: String, onBack: () -> Unit, vm: SymbolViewModel = viewModel()) {
    LaunchedEffect(symbol) { vm.load(symbol) }
    val read by vm.read.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val news by vm.news.collectAsStateWithLifecycle()
    val bt by vm.backtest.collectAsStateWithLifecycle()
    val backtesting by vm.backtesting.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val journalOpen by vm.journalOpen.collectAsStateWithLifecycle()
    val signals by vm.signalsToday.collectAsStateWithLifecycle()
    val onDesk by vm.onDesk.collectAsStateWithLifecycle()
    var now by remember { mutableStateOf(Sessions.nowTs()) }
    var logging by remember { mutableStateOf<JournalDraft?>(null) }
    var closing by remember { mutableStateOf(false) }
    var range by rememberSaveable { mutableStateOf(ChartRange.SESSION) }
    LaunchedEffect(Unit) { while (true) { now = Sessions.nowTs(); delay(1000) } }

    val tl = read?.timeline
    val open = tl?.open
    val plan = tl?.armed?.firstOrNull()

    LazyColumn(Modifier.fillMaxSize()) {
        item { Header(symbol, read, now, refreshing, onBack, vm::refresh) }
        item {
            when (range) {
                ChartRange.SESSION -> SessionChart(frame = read?.frame, forming = read?.forming, plan = plan, trade = open, lastPrice = read?.price)
                ChartRange.FIVE -> RecentSessionsChart(read)
                ChartRange.THIRTY -> HistoryWindowChart(read)
            }
        }
        item {
            Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) {
                Segmented(ChartRange.values().map { it to it.label }, range, { range = it })
            }
        }
        item { Legend(range) }
        val err = read?.error
        if (err != null) {
            item { Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) { InlineNotice(if (read?.hasData == true) NoticeKind.WARNING else NoticeKind.ERROR, err) } }
        }
        item { SectionLabel("Verdict", trailing = read?.verdict?.let { "${it.action.label} · ${it.confidence.label.lowercase()}" }) }
        item { VerdictCard(read?.verdict, now, Modifier.padding(horizontal = Space.lg)) }
        val analysis = read?.analysis
        item { SectionLabel("Analysis", trailing = analysis?.let { "print ${Fmt.timeNySeconds(it.priceTs)} ET" }) }
        item {
            AnalysisBlock(
                a = analysis,
                evidence = analysis?.nearest?.let { n -> bt?.data?.perSetup?.get(n.kind) },
                headlines = news?.data,
                now = now,
                modifier = Modifier.padding(horizontal = Space.lg)
            )
        }
        val history = read?.history
        val historyRead = read?.historyRead
        item { SectionLabel("Performance", trailing = historyRead?.let { "${it.sessions} sessions · to ${Fmt.dateCompact(it.to)}" }) }
        item { PerformanceBlock(history, historyRead, Modifier.padding(horizontal = Space.lg)) }
        if (history != null && !history.isEmpty) {
            item { SectionLabel("Sessions", trailing = "newest first · ${if (history.hasLive) "today live" else "last closed"}") }
            item { SessionsTable(history, Modifier.padding(horizontal = Space.lg)) }
        }
        if (open != null) {
            item { SectionLabel("Open trade") }
            item { OpenTradeCard(open, read?.price, journalOpen, onLog = { logging = draftFromTrade(symbol, open) }, onClose = { closing = true }) }
        }
        if (journalOpen != null && open == null) {
            item { SectionLabel("Journal") }
            item {
                Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) {
                    Text("Open in the journal since ${Fmt.timeNy(journalOpen!!.entryTs)} ET · in ${Fmt.price(journalOpen!!.entry)} · stop ${Fmt.price(journalOpen!!.stop)} · ${Fmt.shares(journalOpen!!.shares)} sh", style = TapeType.body01, color = Carbon.textSecondary)
                    Spacer(Modifier.height(Space.sm))
                    SecondaryButton("Close in journal", Modifier.fillMaxWidth()) { closing = true }
                }
            }
        }
        item { SectionLabel("Setups", trailing = if (tl != null) "${tl.entriesTaken} of ${config.maxTradesPerDay} entries" else null) }
        if (tl == null) {
            item { Tile(Modifier.padding(horizontal = Space.lg)) { Text("No completed 5-minute bars for this session yet.", style = TapeType.body01, color = Carbon.textSecondary) } }
        } else {
            item {
                Column(Modifier.padding(horizontal = Space.lg).background(Carbon.layer01)) {
                    Setups.PRIORITY.filter { it in config.enabledSetups }.forEach { k ->
                        val st = tl.statuses[k]
                        val armed = tl.armed.firstOrNull { it.kind == k }
                        SetupRow(k, st, armed, config, journalOpen == null && open == null, onLog = { p -> logging = draftFromPlan(symbol, p, config) })
                    }
                    if (tl.closed.isNotEmpty()) {
                        tl.closed.forEach { t -> ClosedTradeRow(t) }
                    }
                }
            }
        }
        item { SectionLabel("Levels", trailing = read?.levels?.let { "as of ${Fmt.timeNy(it.ts)} ET" }) }
        item { LevelsBlock(read?.levels, read?.frame?.preVolume) }
        item { SectionLabel("Signals today", trailing = "${signals.size}") }
        if (signals.isEmpty()) {
            item { Box(Modifier.padding(horizontal = Space.lg)) { Text("Nothing emitted yet for this session.", style = TapeType.body01, color = Carbon.textHelper) } }
        } else {
            item {
                Column(Modifier.padding(horizontal = Space.lg).background(Carbon.layer01).padding(horizontal = Space.md)) {
                    signals.forEach { s -> SignalRow(s) }
                }
            }
        }
        item { SectionLabel("Evidence", trailing = "last 60 sessions") }
        item { EvidenceBlock(bt, backtesting, onRun = { vm.runBacktest(it) }) }
        item { SectionLabel("Headlines", trailing = news?.let { feedLabel(it.status, it.fetchedAt, now) }) }
        item { HeadlinesBlock(news, now) }
        item {
            Spacer(Modifier.height(Space.lg))
            Box(Modifier.padding(horizontal = Space.sm)) {
                if (onDesk) GhostButton("Remove $symbol from the desk", danger = true) { vm.removeFromDesk(); onBack() }
                else GhostButton("Add $symbol to the desk") { vm.addToDesk() }
            }
            Spacer(Modifier.height(Space.xxl))
        }
    }

    logging?.let { d ->
        TradeDialog(d, title = "Log $symbol", lockSymbol = true, onDismiss = { logging = null }, onSave = { vm.logTrade(it); logging = null })
    }
    if (closing && journalOpen != null) {
        val e = journalOpen!!
        val engineExit = open?.let { null } ?: tl?.closed?.lastOrNull()
        val draft = JournalDraft.from(e).copy(
            exit = engineExit?.exit?.let { Fmt.twoDecimal(it) } ?: read?.price?.let { Fmt.twoDecimal(it) } ?: "",
            exitReason = engineExit?.exitReason?.label ?: ""
        )
        TradeDialog(draft, title = "Close $symbol", lockSymbol = true, onDismiss = { closing = false }, onSave = { vm.updateTrade(it, e); closing = false })
    }
}

private fun draftFromTrade(symbol: String, t: Trade): JournalDraft = JournalDraft(
    symbol = symbol, kind = t.kind, entryTs = t.entryTs,
    entry = Fmt.twoDecimal(t.entry), stop = Fmt.twoDecimal(t.initialStop), target = Fmt.twoDecimal(t.target),
    shares = t.shares.toString()
)

private fun draftFromPlan(symbol: String, p: Plan, config: DeskConfig): JournalDraft = JournalDraft(
    symbol = symbol, kind = p.kind, entryTs = Sessions.nowTs(),
    entry = Fmt.twoDecimal(p.trigger), stop = Fmt.twoDecimal(p.stop), target = Fmt.twoDecimal(p.target),
    shares = Risk.size(config, p.trigger, p.stop).shares.toString()
)

private fun feedLabel(status: FeedStatus, ts: Long, now: Long): String = when (status) {
    FeedStatus.LIVE -> "fetched ${Fmt.age(ts, now)} ago"
    FeedStatus.CACHED -> "cached ${Fmt.age(ts, now)} ago"
    FeedStatus.STALE -> "stale · ${Fmt.age(ts, now)} old"
    FeedStatus.FAILED -> "unavailable"
}

@Composable
private fun Header(symbol: String, read: SymbolRead?, now: Long, refreshing: Boolean, onBack: () -> Unit, onRefresh: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = Space.xs, end = Space.xs, top = Space.sm, bottom = Space.sm), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Carbon.textSecondary, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(symbol, style = TapeType.heading03, color = Carbon.textPrimary)
            Text(read?.name?.ifBlank { null } ?: "—", style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(Fmt.price(read?.price), style = TapeType.numLarge, color = Carbon.textPrimary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                SignedFigure(Fmt.signedPct(read?.dayPct), read?.dayPct, TapeType.num)
                Spacer(Modifier.width(Space.sm))
                val ts = read?.priceTs
                val stale = ts == null || now - ts > 180
                Text(
                    if (ts == null) "no print" else "${Fmt.timeNySeconds(ts)} ET",
                    style = TapeType.code01, color = if (stale) Carbon.warning else Carbon.textHelper
                )
            }
        }
        Box(Modifier.size(48.dp).clickable(enabled = !refreshing, onClick = onRefresh), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", tint = if (refreshing) Carbon.textDisabled else Carbon.textSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

/** What the chart shows: today's session on its fixed axis, the last five sessions, or the last thirty days. */
enum class ChartRange(val label: String) { SESSION("Session"), FIVE("5 sessions"), THIRTY("30 sessions") }

@Composable
private fun Legend(range: ChartRange) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
        when (range) {
            ChartRange.SESSION -> {
                LegendItem(Carbon.vwap, "VWAP ±1σ"); LegendItem(Carbon.ema9, "9 EMA"); LegendItem(Carbon.ema20, "20 EMA")
                LegendItem(Carbon.textHelper, "OR"); LegendItem(Carbon.levelPrev, "Prev"); LegendItem(Carbon.levelPre, "PM")
            }
            ChartRange.FIVE -> {
                LegendItem(Carbon.vwap, "VWAP per session"); LegendItem(Carbon.ema9, "9 EMA"); LegendItem(Carbon.ema20, "20 EMA")
                LegendItem(Carbon.levelPrev, "Prev close"); LegendItem(Carbon.daySeparator, "Session")
            }
            ChartRange.THIRTY -> {
                LegendItem(Carbon.sma20, "20 SMA"); LegendItem(Carbon.sma10, "10 SMA"); LegendItem(Carbon.levelWindow, "30d high / low")
                LegendItem(Carbon.volumeAvg, "Avg volume")
            }
        }
    }
}

/** The last five sessions' 5-minute bars end to end: VWAP anchored at each open, the EMAs continuous across sessions. */
private class RecentView(
    val bars: List<Bar>, val separators: List<Int>, val xLabels: List<Pair<Int, String>>,
    val vwap: DoubleArray, val ema9: DoubleArray, val ema20: DoubleArray
)

private fun recentView(sessions: List<Pair<java.time.LocalDate, List<Bar>>>): RecentView {
    val bars = sessions.flatMap { it.second }
    val separators = ArrayList<Int>()
    val xLabels = ArrayList<Pair<Int, String>>()
    val vwap = DoubleArray(bars.size) { Double.NaN }
    var i = 0
    sessions.forEachIndexed { k, (d, list) ->
        if (list.isEmpty()) return@forEachIndexed
        if (k > 0) separators.add(i)
        xLabels.add(i to Fmt.dateCompact(d))
        val v = Indicators.vwap(list).vwap
        for (j in list.indices) vwap[i + j] = v[j]
        i += list.size
    }
    val closes = DoubleArray(bars.size) { bars[it].close }
    return RecentView(bars, separators, xLabels, vwap, Indicators.ema(closes, 9), Indicators.ema(closes, 20))
}

@Composable
private fun RecentSessionsChart(read: SymbolRead?) {
    val sessions = read?.recentSessions ?: emptyList()
    val view = remember(sessions) { recentView(sessions) }
    val forming = read?.forming != null && sessions.lastOrNull()?.first == read.sessionDate
    val levels = ArrayList<ChartLevel>()
    read?.levels?.prevClose?.let { levels.add(ChartLevel(it, "Prev close", Carbon.levelPrev)) }
    CandleChart(
        bars = view.bars,
        series = listOf(
            ChartSeries(view.vwap, Carbon.vwap, 2f, "VWAP"),
            ChartSeries(view.ema9, Carbon.ema9, 1.5f, "9 EMA"),
            ChartSeries(view.ema20, Carbon.ema20, 1.5f, "20 EMA")
        ),
        levels = levels,
        separators = view.separators,
        xLabels = view.xLabels,
        formingLast = forming,
        lastPrice = read?.price,
        readout = { i ->
            val b = view.bars[i]
            val v = view.vwap[i].takeUnless { it.isNaN() }?.let { "  VWAP ${Fmt.price(it)}" } ?: ""
            "${Fmt.dateCompact(Sessions.dateOf(b.ts))} ${Fmt.timeNy(b.ts)}  O ${Fmt.price(b.open)}  H ${Fmt.price(b.high)}  L ${Fmt.price(b.low)}  C ${Fmt.price(b.close)}  V ${Fmt.volume(b.volume)}$v"
        },
        emptyText = "No 5-minute history for this name yet"
    )
}

/** The thirty-session window as daily candles with the averages, the window's extremes and the volume baseline. */
private class HistoryView(
    val bars: List<Bar>, val sma20: DoubleArray, val sma10: DoubleArray, val avgVol: DoubleArray,
    val levels: List<ChartLevel>, val xLabels: List<Pair<Int, String>>
)

private fun historyView(h: HistoryFrame): HistoryView {
    val s = h.windowStart
    val n = h.windowRows.size
    val bars = h.windowRows.map { it.bar }
    val levels = ArrayList<ChartLevel>()
    if (!h.high.isNaN()) levels.add(ChartLevel(h.high, "${n}d high", Carbon.levelWindow))
    if (!h.low.isNaN()) levels.add(ChartLevel(h.low, "${n}d low", Carbon.levelWindow))
    // One label per week: the first session after each weekend.
    val xLabels = ArrayList<Pair<Int, String>>()
    h.windowRows.forEachIndexed { i, r ->
        if (i == 0 || r.date.dayOfWeek.value < h.windowRows[i - 1].date.dayOfWeek.value) xLabels.add(i to Fmt.dateCompact(r.date))
    }
    return HistoryView(
        bars, h.sma20.copyOfRange(s, s + n), h.sma10.copyOfRange(s, s + n), h.avgVolumeBefore.copyOfRange(s, s + n), levels, xLabels
    )
}

@Composable
private fun HistoryWindowChart(read: SymbolRead?) {
    val h = read?.history
    val view = remember(h) { h?.takeUnless { it.isEmpty }?.let { historyView(it) } }
    if (h == null || view == null) {
        CandleChart(bars = emptyList(), readout = { "" }, emptyText = "No daily history for this name yet")
        return
    }
    CandleChart(
        bars = view.bars,
        series = listOf(ChartSeries(view.sma20, Carbon.sma20, 1.5f, "20 SMA"), ChartSeries(view.sma10, Carbon.sma10, 1f, "10 SMA")),
        levels = view.levels,
        xLabels = view.xLabels,
        formingLast = h.hasLive && h.liveIndex == h.lastIndex,
        lastPrice = read.price,
        volumeReference = view.avgVol,
        readout = { i ->
            val r = h.windowRows[i]
            "${Fmt.dateShort(r.date)}  O ${Fmt.price(r.bar.open)}  H ${Fmt.price(r.bar.high)}  L ${Fmt.price(r.bar.low)}  C ${Fmt.price(r.close)}  ${Fmt.signedPct(r.changePct)}  V ${Fmt.volume(r.volume)}" +
                (view.avgVol[i].takeUnless { it.isNaN() }?.let { "  avg ${Fmt.volume(it)}" } ?: "")
        },
        emptyText = "No daily history for this name yet"
    )
}

@Composable
private fun LegendItem(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 12.dp, height = 2.dp).background(color))
        Spacer(Modifier.width(4.dp))
        Text(label, style = TapeType.helper01, color = Carbon.textHelper)
    }
}

@Composable
private fun OpenTradeCard(t: Trade, price: Double?, journalOpen: JournalEntity?, onLog: () -> Unit, onClose: () -> Unit) {
    val r = price?.let { t.openR(it) }
    Tile(Modifier.padding(horizontal = Space.lg), bordered = true) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tag("Long ${t.kind.short}", TagStyle.GREEN)
            Spacer(Modifier.width(Space.sm))
            Text("since ${Fmt.timeNy(t.entryTs)} ET", style = TapeType.helper01, color = Carbon.textHelper, modifier = Modifier.weight(1f))
            SignedFigure(Fmt.r(r), r, TapeType.numLarge)
        }
        Spacer(Modifier.height(Space.md))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Stat("Entry", Fmt.price(t.entry), Modifier.weight(1f), sub = "${Fmt.shares(t.shares)} sh")
            Stat("Stop", Fmt.price(t.stop), Modifier.weight(1f), tone = Carbon.error, sub = "locks ${Fmt.r(Risk.r(t.entry, t.initialStop, t.stop), 1)}")
            Stat("Target", Fmt.price(t.target), Modifier.weight(1f), tone = Carbon.success, sub = "${Fmt.r(Risk.r(t.entry, t.initialStop, t.target), 1)}")
        }
        Spacer(Modifier.height(Space.md))
        Text(
            "Best ${Fmt.r(t.mfeR, 1)} · worst ${Fmt.r(t.maeR, 1)} · risk ${Fmt.money(t.risk * t.shares)}" + (t.partialPrice?.let { " · half off at ${Fmt.price(it)}" } ?: ""),
            style = TapeType.helper01, color = Carbon.textHelper
        )
        Spacer(Modifier.height(Space.md))
        if (journalOpen == null) PrimaryButton("Log this trade in the journal", Modifier.fillMaxWidth(), onClick = onLog)
        else SecondaryButton("Close in journal", Modifier.fillMaxWidth(), onClick = onClose)
    }
}

@Composable
private fun SetupRow(k: SetupKind, st: SetupStatus?, armed: Plan?, config: DeskConfig, canLog: Boolean, onLog: (Plan) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.md)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(k.label, style = TapeType.heading01, color = Carbon.textPrimary, modifier = Modifier.weight(1f))
            val (label, style) = when (st) {
                is SetupStatus.Armed -> "Armed" to TagStyle.BLUE
                is SetupStatus.Blocked -> "Blocked" to TagStyle.WARM
                is SetupStatus.Done -> "Done" to TagStyle.GRAY
                is SetupStatus.Waiting -> "Waiting" to TagStyle.OUTLINE
                null -> "Pre-open" to TagStyle.GRAY
            }
            Tag(label, style)
        }
        Spacer(Modifier.height(4.dp))
        Text(st?.text ?: "Evaluated from the first 5-minute close after 9:30", style = TapeType.body01, color = Carbon.textSecondary)
        if (armed != null) {
            Spacer(Modifier.height(Space.md))
            val sizing = Risk.size(config, armed.trigger, armed.stop)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
                Stat("Buy stop", Fmt.price(armed.trigger), Modifier.weight(1f), tone = Carbon.link)
                Stat("Stop", Fmt.price(armed.stop), Modifier.weight(1f), tone = Carbon.error, sub = "−${Fmt.pct(armed.riskPct)}")
                Stat("Target", Fmt.price(armed.target), Modifier.weight(1f), tone = Carbon.success, sub = "${Fmt.oneDecimal(armed.rewardRisk)}R")
            }
            Spacer(Modifier.height(Space.sm))
            Text(
                if (sizing.shares > 0) "${Fmt.shares(sizing.shares)} shares · cost ${Fmt.money(sizing.cost)} · risk ${Fmt.money(sizing.riskDollars)} · armed ${Fmt.timeNy(armed.armedTs)} ET"
                else "Size 0 — ${sizing.note}",
                style = TapeType.helper01, color = Carbon.textHelper
            )
            armed.cautions.forEach { c ->
                Spacer(Modifier.height(4.dp))
                Row { Text("▲ ", style = TapeType.helper01, color = Carbon.warning); Text(c, style = TapeType.helper01, color = Carbon.textSecondary) }
            }
            if (canLog && sizing.shares > 0) {
                Spacer(Modifier.height(Space.sm))
                GhostButton("Log as taken", onClick = { onLog(armed) })
            }
        }
    }
    Rule()
}

@Composable
private fun ClosedTradeRow(t: Trade) {
    val r = t.r
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.md), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("${t.kind.label} — ${t.exitReason?.label ?: "closed"}", style = TapeType.heading01, color = Carbon.textPrimary)
            Text("in ${Fmt.price(t.entry)} at ${Fmt.timeNy(t.entryTs)} · out ${Fmt.price(t.exit)} at ${Fmt.timeNy(t.exitTs)} · best ${Fmt.r(t.mfeR, 1)}", style = TapeType.helper01, color = Carbon.textHelper)
        }
        SignedFigure(Fmt.r(r), r, TapeType.numMedium)
    }
    Rule()
}

@Composable
private fun LevelsBlock(lv: Levels?, preVolume: Long?) {
    Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) {
        if (lv == null) { Text("No levels until the session prints.", style = TapeType.body01, color = Carbon.textSecondary); return@Tile }
        KeyRow("Yesterday's close", Fmt.price(lv.prevClose), note = lv.gapPct?.let { "opened ${Fmt.signedPct(it)} · gap" })
        KeyRow("Yesterday's high / low", "${Fmt.price(lv.prevHigh)} / ${Fmt.price(lv.prevLow)}")
        KeyRow("Pre-market high / low", "${Fmt.price(lv.preHigh)} / ${Fmt.price(lv.preLow)}", note = if (preVolume != null && preVolume > 0) "${Fmt.volume(preVolume)} traded pre-market" else null)
        KeyRow("Open", Fmt.price(lv.open))
        KeyRow("Opening range (${lv.orMinutes}m)", if (lv.orHigh != null) "${Fmt.price(lv.orLow)} – ${Fmt.price(lv.orHigh)}" else "forming")
        KeyRow("Session high / low", "${Fmt.price(lv.hod)} / ${Fmt.price(lv.lod)}", note = lv.rangePosPct?.let { "price at ${Fmt.pct(it, 0)} of the range" })
        KeyRow("VWAP", Fmt.price(lv.vwap), tone = when { lv.vsVwapPct == null -> Carbon.textPrimary; lv.vsVwapPct!! >= 0 -> Carbon.success; else -> Carbon.error }, note = lv.vsVwapPct?.let { "price ${Fmt.signedPct(it)} vs VWAP" + (lv.vwapSigma?.takeIf { s -> s > 0.0 }?.let { s -> " · σ ${Fmt.price(s)}" } ?: "") })
        KeyRow("9 / 20 EMA (5m)", "${Fmt.price(lv.ema9)} / ${Fmt.price(lv.ema20)}", note = if (lv.ema9 != null && lv.ema20 != null) (if (lv.ema9 > lv.ema20) "9 over 20 — uptrend" else "9 under 20") else null)
        KeyRow("ATR (5m, 14)", Fmt.price(lv.atr), note = lv.atrPct?.let { "${Fmt.pct(it, 2)} of price" })
        KeyRow("RSI (5m, 14)", Fmt.oneDecimal(lv.rsi))
        KeyRow("Relative volume", Fmt.ratio(lv.relVolume), note = "vs the same minute of prior sessions", tone = if ((lv.relVolume ?: 0.0) >= 1.0) Carbon.success else Carbon.textPrimary)
        KeyRow("Volume today", Fmt.volume(lv.cumVolume), note = lv.avgDailyVolume?.let { "${Fmt.pct(lv.cumVolume * 100.0 / it, 0)} of a normal day (${Fmt.volume(it)})" })
        KeyRow("Daily ATR (14)", Fmt.price(lv.dailyAtr), note = lv.dailyAtr?.let { a -> if (lv.hod > lv.lod) "today's range ${Fmt.ratio((lv.hod - lv.lod) / a)} of it" else null }, divider = false)
    }
}

@Composable
private fun SignalRow(s: SignalEntity) {
    val type = runCatching { SignalType.valueOf(s.type) }.getOrNull()
    val style = when (type) {
        SignalType.ENTRY -> TagStyle.GREEN
        SignalType.EXIT -> if (Regex("[−-]\\d").containsMatchIn(s.text.substringAfterLast('·'))) TagStyle.RED else TagStyle.GREEN
        SignalType.ARMED, SignalType.UPDATED -> TagStyle.BLUE
        SignalType.STOP_MOVED, SignalType.PARTIAL -> TagStyle.TEAL
        SignalType.MISSED, SignalType.INVALIDATED, SignalType.EXPIRED -> TagStyle.WARM
        null -> TagStyle.GRAY
    }
    Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), verticalAlignment = Alignment.Top) {
        Text(Fmt.timeNy(s.ts), style = TapeType.code01, color = Carbon.textHelper, modifier = Modifier.width(44.dp).padding(top = 4.dp))
        Tag(type?.label ?: s.type, style)
        Spacer(Modifier.width(Space.sm))
        Text(s.text, style = TapeType.bodyCompact01, color = Carbon.textSecondary, modifier = Modifier.weight(1f).padding(top = 2.dp))
    }
    Rule()
}

@Composable
private fun EvidenceBlock(bt: Feed<BacktestResult?>?, running: Boolean, onRun: (Boolean) -> Unit) {
    Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) {
        val r = bt?.data
        if (r == null) {
            Text(
                if (bt != null && bt.status == FeedStatus.FAILED) "No 5-minute history came back from Yahoo for this name."
                else "Replay the current rule set over the last 60 sessions of this name. Same engine, same settings, so the numbers describe exactly what the desk would have signalled.",
                style = TapeType.body01, color = Carbon.textSecondary
            )
            Spacer(Modifier.height(Space.md))
            PrimaryButton(if (running) "Replaying…" else "Run replay", Modifier.fillMaxWidth(), enabled = !running) { onRun(false) }
            return@Tile
        }
        Text("${r.sessionsTested} sessions · ${Fmt.dateShort(r.from)} – ${Fmt.dateShort(r.to)} · ${r.warmupSkipped} warm-up skipped", style = TapeType.helper01, color = Carbon.textHelper)
        Spacer(Modifier.height(Space.md))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Stat("Trades", "${r.overall.entries}", Modifier.weight(1f), sub = "${r.overall.plansArmed} plans armed")
            Stat("Hit rate", Fmt.pct(r.overall.hitRatePct, 0), Modifier.weight(1f), sub = "${r.overall.wins}W · ${r.overall.losses}L")
            Column(Modifier.weight(1f)) {
                Text("Expectancy", style = TapeType.label01, color = Carbon.textHelper)
                Spacer(Modifier.height(4.dp))
                SignedFigure(Fmt.r(r.overall.expectancyR), r.overall.expectancyR, TapeType.numMedium)
                Text("per trade", style = TapeType.helper01, color = Carbon.textHelper)
            }
        }
        Spacer(Modifier.height(Space.md))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Column(Modifier.weight(1f)) {
                Text("Total", style = TapeType.label01, color = Carbon.textHelper)
                Spacer(Modifier.height(4.dp))
                SignedFigure(Fmt.r(r.overall.totalR, 1), r.overall.totalR, TapeType.numMedium)
            }
            Stat("Profit factor", r.overall.profitFactor?.let { if (it.isInfinite()) "∞" else Fmt.twoDecimal(it) } ?: "—", Modifier.weight(1f))
            Stat("Max drawdown", "−${Fmt.oneDecimal(r.overall.maxDrawdownR)}R", Modifier.weight(1f), sub = "${r.overall.maxConsecutiveLosses} losses in a row")
        }
        Spacer(Modifier.height(Space.lg))
        Row(Modifier.fillMaxWidth()) {
            Text("Setup", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(1.4f))
            Text("N", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.5f))
            Text("Hit", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.7f))
            Text("Exp R", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.9f))
            Text("Best", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.8f))
        }
        Spacer(Modifier.height(Space.xs))
        Rule()
        r.perSetup.values.forEach { s -> StatsRow(s) }
        if (r.trades.isNotEmpty()) {
            Spacer(Modifier.height(Space.md))
            Text("Last trades", style = TapeType.labelStrong, color = Carbon.textHelper)
            Spacer(Modifier.height(Space.xs))
            r.trades.takeLast(8).reversed().forEach { t ->
                Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${Fmt.dateCompact(t.date)} ${Fmt.timeNy(t.entryTs)}", style = TapeType.code01, color = Carbon.textHelper, modifier = Modifier.weight(1.25f), maxLines = 1)
                    Text(t.kind.short, style = TapeType.code01, color = Carbon.textSecondary, modifier = Modifier.weight(0.55f), maxLines = 1)
                    Text("${Fmt.price(t.entry)}→${Fmt.price(t.exit)}", style = TapeType.code01, color = Carbon.textSecondary, modifier = Modifier.weight(1.3f), maxLines = 1)
                    Text(t.reason.short, style = TapeType.helper01, color = Carbon.textHelper, modifier = Modifier.weight(0.9f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SignedFigure(Fmt.r(t.r, 1), t.r, TapeType.numSmall)
                }
            }
        }
        Spacer(Modifier.height(Space.md))
        Text(BacktestResult.METHOD, style = TapeType.helper01, color = Carbon.textHelper)
        Spacer(Modifier.height(Space.sm))
        Text("Computed ${Fmt.timeNy(r.computedAt)} ET", style = TapeType.code01, color = Carbon.textHelper)
        Spacer(Modifier.height(Space.md))
        GhostButton(if (running) "Replaying…" else "Replay again with fresh history") { if (!running) onRun(true) }
    }
}

@Composable
private fun StatsRow(s: SetupStats) {
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1.4f)) {
            Text(s.kind?.short ?: "All", style = TapeType.numStrong, color = Carbon.textPrimary, maxLines = 1)
            Text(s.kind?.label ?: "every setup", style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("${s.entries}", style = TapeType.num, color = Carbon.textSecondary, modifier = Modifier.weight(0.5f))
        Text(Fmt.pct(s.hitRatePct, 0), style = TapeType.num, color = Carbon.textSecondary, modifier = Modifier.weight(0.7f))
        SignedFigure(Fmt.r(s.expectancyR), s.expectancyR, TapeType.num, Modifier.weight(0.9f))
        Text(s.avgMfeR?.let { Fmt.r(it, 1) } ?: "—", style = TapeType.num, color = Carbon.textSecondary, modifier = Modifier.weight(0.8f))
    }
    Rule()
}

@Composable
private fun HeadlinesBlock(news: Feed<List<Headline>>?, now: Long) {
    Column(Modifier.padding(horizontal = Space.lg).background(Carbon.layer01).padding(horizontal = Space.md)) {
        val list = news?.data ?: emptyList()
        if (list.isEmpty()) {
            Text(if (news == null) "Loading…" else "No headlines attached to this symbol.", style = TapeType.body01, color = Carbon.textHelper, modifier = Modifier.padding(vertical = Space.md))
        }
        list.forEach { h ->
            Column(Modifier.fillMaxWidth().padding(vertical = Space.sm)) {
                Text(h.title, style = TapeType.body01, color = Carbon.textPrimary)
                Spacer(Modifier.height(2.dp))
                Text("${Fmt.age(h.publishedTs, now)} ago · ${h.publisher}", style = TapeType.helper01, color = Carbon.textHelper)
            }
            Rule()
        }
    }
}

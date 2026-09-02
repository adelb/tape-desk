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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tape.desk.TapeApp
import com.tape.desk.core.Fmt
import com.tape.desk.data.db.WatchEntity
import com.tape.desk.data.repo.DeskState
import com.tape.desk.data.repo.FeedStatus
import com.tape.desk.data.repo.Prefs
import com.tape.desk.data.repo.SymbolRead
import com.tape.desk.data.repo.WatchRepository
import com.tape.desk.engine.Bias
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.MarketContext
import com.tape.desk.engine.Phase
import com.tape.desk.engine.Regime
import com.tape.desk.engine.Sessions
import com.tape.desk.engine.SetupStatus
import com.tape.desk.engine.Setups
import com.tape.desk.service.DeskService
import com.tape.desk.ui.components.Field
import com.tape.desk.ui.components.InlineNotice
import com.tape.desk.ui.components.NoticeKind
import com.tape.desk.ui.components.PrimaryButton
import com.tape.desk.ui.components.Rule
import com.tape.desk.ui.components.ScreenHeader
import com.tape.desk.ui.components.SectionLabel
import com.tape.desk.ui.components.SignedFigure
import com.tape.desk.ui.components.Stat
import com.tape.desk.ui.components.StatusDot
import com.tape.desk.ui.components.Tag
import com.tape.desk.ui.components.TagStyle
import com.tape.desk.ui.components.Tile
import com.tape.desk.ui.components.ToggleRow
import com.tape.desk.ui.components.actionStyle
import com.tape.desk.ui.components.biasStyle
import com.tape.desk.ui.components.biasTone
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DeskViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as TapeApp).container
    val desk: StateFlow<DeskState> = c.desk.state
    val watch: StateFlow<List<WatchEntity>> = c.watch.observe().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val prefs: StateFlow<Prefs> = c.settings.prefs
    val config: StateFlow<DeskConfig> = c.settings.config
    val notice = MutableStateFlow<String?>(null)
    val suggestions = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val busy = MutableStateFlow(false)

    private var foregroundLoop: Job? = null
    private var searchJob: Job? = null

    fun refresh() {
        if (busy.value) return
        viewModelScope.launch {
            busy.value = true
            runCatching { c.desk.refreshAll() }
            busy.value = false
        }
    }

    /** While the screen is visible and the service is off, the screen itself polls. */
    fun startForegroundPolling() {
        foregroundLoop?.cancel()
        foregroundLoop = viewModelScope.launch {
            var first = true
            while (isActive) {
                val p = prefs.value
                if (!p.liveDesk || first) {
                    first = false
                    if (watch.value.isNotEmpty() || desk.value.reads.isEmpty()) runCatching { c.desk.refreshAll() }
                }
                delay(p.pollSeconds * 1000L)
            }
        }
    }

    fun stopForegroundPolling() { foregroundLoop?.cancel(); foregroundLoop = null }

    fun setLiveDesk(on: Boolean) {
        viewModelScope.launch {
            c.settings.savePrefs(prefs.value.copy(liveDesk = on))
            if (on) DeskService.start(getApplication()) else DeskService.stop(getApplication())
            if (on && !c.notifier.enabled()) notice.value = "Notifications are off for Tape — signals will only show inside the app"
        }
    }

    fun search(query: String) {
        searchJob?.cancel()
        if (query.isBlank()) { suggestions.value = emptyList(); return }
        searchJob = viewModelScope.launch {
            delay(250)
            suggestions.value = runCatching { c.market.search(query) }.getOrDefault(emptyList())
        }
    }

    fun add(symbol: String, name: String) {
        val s = symbol.trim().uppercase()
        if (s.isEmpty()) return
        viewModelScope.launch {
            val ok = c.watch.add(s, name)
            notice.value = if (ok) null else "The desk holds ${WatchRepository.MAX_SYMBOLS} names — remove one first"
            suggestions.value = emptyList()
            if (ok) {
                if (name.isBlank()) {
                    val found = runCatching { c.market.search(s) }.getOrDefault(emptyList()).firstOrNull { it.first == s }
                    if (found != null) c.watch.rename(s, found.second)
                }
                runCatching { c.desk.refreshAll() }
            }
        }
    }

    fun remove(symbol: String) { viewModelScope.launch { c.watch.remove(symbol); runCatching { c.desk.refreshAll() } } }
}

@Composable
fun DeskScreen(onOpen: (String) -> Unit, vm: DeskViewModel = viewModel()) {
    val state by vm.desk.collectAsStateWithLifecycle()
    val watch by vm.watch.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var now by remember { mutableStateOf(Sessions.nowTs()) }

    LifecycleStartEffect(Unit) {
        vm.startForegroundPolling()
        onStopOrDispose { vm.stopForegroundPolling() }
    }
    LaunchedEffect(Unit) { while (true) { now = Sessions.nowTs(); delay(1000) } }

    val phase = Sessions.phase(now)
    val readsBySymbol = remember(state) { state.reads.associateBy { it.symbol } }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                title = "Desk",
                subtitle = headerLine(state, phase, now),
                trailing = {
                    Box(Modifier.size(48.dp).clickable(enabled = !busy) { vm.refresh() }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", tint = if (busy) Carbon.textDisabled else Carbon.textSecondary, modifier = Modifier.size(20.dp))
                    }
                }
            )
        }
        item { ContextStrip(state.context, phase) }
        item { Spacer(Modifier.height(Space.sm)) }
        item { RailsStrip(state, config) }
        if (state.reads.any { it.analysis != null }) {
            item { Spacer(Modifier.height(Space.sm)) }
            item { TapeStrip(state.reads) }
        }
        if (state.rails.standAside) {
            item {
                Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) {
                    InlineNotice(NoticeKind.WARNING, "Stand aside", state.rails.reason)
                }
            }
        }
        if (state.rateLimited) {
            item {
                Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) {
                    InlineNotice(NoticeKind.INFO, "Yahoo is throttling", "Polls are slowed until it stops answering 429. Numbers stay stamped with their own time.")
                }
            }
        }
        item {
            ToggleRow(
                label = "Live desk",
                checked = prefs.liveDesk,
                onChange = vm::setLiveDesk,
                helper = if (prefs.liveDesk) "Polling every ${prefs.pollSeconds}s in the background, 8:00–16:10 ET · notifies on signals"
                else "Off — the desk only updates while this screen is open"
            )
        }
        if (notice != null) {
            item {
                Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) {
                    InlineNotice(NoticeKind.WARNING, notice!!)
                }
            }
        }
        item { SectionLabel("Watchlist", trailing = "${watch.size} of ${WatchRepository.MAX_SYMBOLS}") }
        if (watch.isEmpty()) {
            item {
                Tile(Modifier.padding(horizontal = Space.lg)) {
                    Text("Nothing on the desk", style = TapeType.heading02, color = Carbon.textPrimary)
                    Spacer(Modifier.height(Space.sm))
                    Text(
                        "Add up to ${WatchRepository.MAX_SYMBOLS} symbols below, or pull gappers in from Scan. Each name is read every poll: session bars, VWAP, opening range, relative volume, and every setup's state.",
                        style = TapeType.body01, color = Carbon.textSecondary
                    )
                }
            }
        }
        items(watch, key = { it.symbol }) { w ->
            WatchRow(w, readsBySymbol[w.symbol], now, onOpen = { onOpen(w.symbol) })
        }
        item { Spacer(Modifier.height(Space.lg)) }
        item {
            Column(Modifier.padding(horizontal = Space.lg)) {
                Field(
                    label = "Add a symbol",
                    value = query,
                    onChange = { query = it.uppercase(); vm.search(it) },
                    placeholder = "NVDA",
                    helper = "Ticker or company name · US equities and ETFs"
                )
                if (suggestions.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().background(Carbon.layer01)) {
                        suggestions.take(6).forEach { (sym, name) ->
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.add(sym, name); query = "" }.padding(horizontal = Space.lg, vertical = Space.md),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(sym, style = TapeType.numStrong, color = Carbon.textPrimary, modifier = Modifier.width(72.dp))
                                Text(name, style = TapeType.body01, color = Carbon.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Rule()
                        }
                    }
                }
                Spacer(Modifier.height(Space.sm))
                PrimaryButton("Add to desk", enabled = query.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    vm.add(query, ""); query = ""
                }
            }
        }
        item { Spacer(Modifier.height(Space.xxl)) }
    }
}

private fun headerLine(state: DeskState, phase: Phase, now: Long): String {
    val poll = if (state.lastPollTs > 0L) "polled ${Fmt.age(state.lastPollTs, now)} ago" else "not polled yet"
    return "${phase.label} · ${Fmt.dateShort(state.date)} · $poll"
}

@Composable
private fun ContextStrip(ctx: MarketContext?, phase: Phase) {
    Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Market", style = TapeType.labelStrong, color = Carbon.textHelper, modifier = Modifier.weight(1f))
            val regime = ctx?.regime ?: Regime.UNKNOWN
            Tag(
                regime.label,
                when (regime) {
                    Regime.RISK_ON -> TagStyle.GREEN
                    Regime.RISK_OFF -> TagStyle.RED
                    Regime.MIXED -> TagStyle.WARM
                    Regime.UNKNOWN -> TagStyle.GRAY
                }
            )
        }
        Spacer(Modifier.height(Space.md))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            val pre = phase == Phase.PRE || phase == Phase.CLOSED
            IndexCell("SPY", ctx?.spy?.dayPct, ctx?.spy?.aboveVwap, pre, Modifier.weight(1f))
            IndexCell("QQQ", ctx?.qqq?.dayPct, ctx?.qqq?.aboveVwap, pre, Modifier.weight(1f))
            Column(Modifier.weight(1f)) {
                Text("VIX", style = TapeType.label01, color = Carbon.textHelper)
                Spacer(Modifier.height(4.dp))
                val v = ctx?.vix
                Text(Fmt.price(v?.last), style = TapeType.numMedium, color = Carbon.textPrimary)
                Text(
                    if (v == null) "no read" else if (v.last < v.prevClose) "down from ${Fmt.price(v.prevClose)}" else "up from ${Fmt.price(v.prevClose)}",
                    style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(Space.md))
        Text(phase.note, style = TapeType.helper01, color = Carbon.textHelper)
    }
}

@Composable
private fun IndexCell(name: String, dayPct: Double?, aboveVwap: Boolean?, preMarket: Boolean, modifier: Modifier) {
    Column(modifier) {
        Text(name, style = TapeType.label01, color = Carbon.textHelper)
        Spacer(Modifier.height(4.dp))
        SignedFigure(Fmt.signedPct(dayPct), dayPct, TapeType.numMedium)
        Text(
            when {
                aboveVwap == true -> "above VWAP"
                aboveVwap == false -> "below VWAP"
                dayPct == null -> "no read"
                preMarket -> "pre-market vs close"
                else -> "no VWAP yet"
            },
            style = TapeType.helper01, color = when (aboveVwap) { true -> Carbon.success; false -> Carbon.error; null -> Carbon.textHelper }
        )
    }
}

@Composable
private fun RailsStrip(state: DeskState, config: DeskConfig) {
    Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Stat("Trades today", "${state.rails.tradesToday} of ${state.rails.maxTrades}", Modifier.weight(1f))
            Column(Modifier.weight(1f)) {
                Text("Realized", style = TapeType.label01, color = Carbon.textHelper)
                Spacer(Modifier.height(4.dp))
                SignedFigure(Fmt.r(state.rails.realizedR), state.rails.realizedR, TapeType.numMedium)
                Text("limit −${Fmt.oneDecimal(state.rails.lossLimitR)}R", style = TapeType.helper01, color = Carbon.textHelper)
            }
            Stat("Risk per trade", Fmt.money(config.riskDollars), Modifier.weight(1f), sub = "${Fmt.oneDecimal(config.riskPerTradePct)}% of ${Fmt.money(config.accountSize)}")
        }
    }
}

/**
 * The desk's read of the whole tape: every analysed name grouped by bias,
 * strongest tally first, so the eye lands on the names worth opening.
 */
@Composable
private fun TapeStrip(reads: List<SymbolRead>) {
    val analysed = reads.mapNotNull { r -> r.analysis?.let { r.symbol to it } }
    Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Tape", style = TapeType.labelStrong, color = Carbon.textHelper, modifier = Modifier.weight(1f))
            Text("${analysed.size} of ${reads.size} names read", style = TapeType.code01, color = Carbon.textHelper)
        }
        Spacer(Modifier.height(Space.sm))
        listOf(Bias.CONSTRUCTIVE, Bias.NEUTRAL, Bias.DEFENSIVE, Bias.NO_READ).forEach { b ->
            val group = analysed.filter { it.second.bias == b }.sortedByDescending { it.second.score }
            if (group.isEmpty()) return@forEach
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(104.dp)) { Tag(b.label, biasStyle(b)) }
                Text(
                    group.joinToString("   ") { (sym, a) -> "$sym ${a.forVotes}–${a.againstVotes}" },
                    style = TapeType.code01, color = Carbon.textSecondary, modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(Modifier.height(Space.xs))
        Text("for–against tally of measured facts · constructive at +3, defensive at −3", style = TapeType.helper01, color = Carbon.textHelper)
    }
}

/** One line per name: price and change on top, the desk's read of it underneath. */
@Composable
private fun WatchRow(w: WatchEntity, read: SymbolRead?, now: Long, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = Space.lg, vertical = Space.md)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(w.symbol, style = TapeType.heading02, color = Carbon.textPrimary)
                Text(w.name.ifBlank { "—" }, style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(Fmt.price(read?.price), style = TapeType.numMedium, color = Carbon.textPrimary)
                SignedFigure(Fmt.signedPct(read?.dayPct), read?.dayPct, TapeType.numSmall)
            }
        }
        Spacer(Modifier.height(Space.sm))
        val line = readLine(read)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tag(line.tag, line.style)
            Spacer(Modifier.width(Space.sm))
            Text(line.text, style = TapeType.bodyCompact01, color = Carbon.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        // The playbook's verdict: what to do with this name right now, in one line.
        read?.verdict?.let { v ->
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Tag(v.action.label, actionStyle(v.action))
                Spacer(Modifier.width(Space.sm))
                Text(v.headline, style = TapeType.bodyCompact01, color = Carbon.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val lv = read?.levels
            val a = read?.analysis
            val parts = ArrayList<String>()
            read?.historyRead?.returnPct?.takeUnless { it.isNaN() }?.let { parts.add("30d ${Fmt.signedPct(it, 0)}") }
            lv?.vsVwapPct?.let { parts.add("VWAP ${Fmt.signedPct(it)}") }
            lv?.relVolume?.let { parts.add("RVOL ${Fmt.ratio(it)}") }
            // The bias tally takes the range's place once there is a read.
            if (a == null) lv?.rangePosPct?.let { parts.add("range ${Fmt.pct(it, 0)}") }
            if (a != null) {
                Text("${a.bias.label} ${a.forVotes}–${a.againstVotes}", style = TapeType.code01, color = biasTone(a.bias), maxLines = 1)
                if (parts.isNotEmpty()) Text(" · ", style = TapeType.code01, color = Carbon.textHelper)
            }
            Text(parts.joinToString(" · ").ifEmpty { " " }, style = TapeType.code01, color = Carbon.textHelper, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val stale = read == null || read.feed == FeedStatus.FAILED || (read.priceTs != null && now - read.priceTs > 180)
            StatusDot(if (read == null) Carbon.layer03 else if (stale) Carbon.warning else Carbon.success)
            Spacer(Modifier.width(6.dp))
            Text(if (read?.priceTs != null) "${Fmt.timeNy(read.priceTs)} ET" else "—", style = TapeType.code01, color = Carbon.textHelper)
        }
    }
    Rule()
}

private data class ReadLine(val tag: String, val style: TagStyle, val text: String)

private fun readLine(read: SymbolRead?): ReadLine {
    if (read == null) return ReadLine("Reading", TagStyle.GRAY, "First poll pending")
    if (read.error != null && !read.hasData) return ReadLine("No data", TagStyle.RED, read.error)
    val tl = read.timeline ?: return ReadLine("Watching", TagStyle.GRAY, "No completed bars yet")
    tl.open?.let { t ->
        val r = read.openR
        return ReadLine(
            "Long ${t.kind.short}", TagStyle.GREEN,
            "${Fmt.r(r)} now · in ${Fmt.price(t.entry)} · stop ${Fmt.price(t.stop)} · target ${Fmt.price(t.target)}"
        )
    }
    tl.armed.firstOrNull()?.let { p ->
        return ReadLine("${p.kind.short} armed", TagStyle.BLUE, "Buy stop ${Fmt.price(p.trigger)} · stop ${Fmt.price(p.stop)} · target ${Fmt.price(p.target)}")
    }
    val last = tl.closed.lastOrNull()
    if (last != null && tl.entriesTaken >= 1 && tl.statuses.values.all { it is SetupStatus.Done }) {
        val r = last.r ?: 0.0
        return ReadLine("Done ${Fmt.r(r)}", if (r > 0) TagStyle.GREEN else if (r < 0) TagStyle.RED else TagStyle.GRAY, "${last.kind.short} ${last.exitReason?.label?.lowercase() ?: "closed"} at ${Fmt.price(last.exit)}")
    }
    val ordered = Setups.PRIORITY.mapNotNull { tl.statuses[it] }
    ordered.firstOrNull { it is SetupStatus.Blocked }?.let { return ReadLine("${it.kind.short} blocked", TagStyle.WARM, it.text) }
    ordered.firstOrNull { it is SetupStatus.Waiting }?.let { return ReadLine("Watching", TagStyle.GRAY, "${it.kind.short}: ${it.text}") }
    ordered.firstOrNull()?.let { return ReadLine("Done", TagStyle.GRAY, it.text) }
    return ReadLine("Watching", TagStyle.GRAY, read.error ?: "Session not open")
}

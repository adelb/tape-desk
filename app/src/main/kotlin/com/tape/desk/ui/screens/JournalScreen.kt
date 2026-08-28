package com.tape.desk.ui.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tape.desk.TapeApp
import com.tape.desk.core.Fmt
import com.tape.desk.data.db.JournalEntity
import com.tape.desk.data.repo.JournalRepository
import com.tape.desk.data.repo.JournalStats
import com.tape.desk.data.repo.JournalSummary
import com.tape.desk.engine.Risk
import com.tape.desk.engine.Sessions
import com.tape.desk.engine.SetupKind
import com.tape.desk.ui.components.EmptyState
import com.tape.desk.ui.components.EquityCurve
import com.tape.desk.ui.components.Field
import com.tape.desk.ui.components.GhostButton
import com.tape.desk.ui.components.KeyRow
import com.tape.desk.ui.components.PrimaryButton
import com.tape.desk.ui.components.Rule
import com.tape.desk.ui.components.ScreenHeader
import com.tape.desk.ui.components.SecondaryButton
import com.tape.desk.ui.components.SectionLabel
import com.tape.desk.ui.components.Segmented
import com.tape.desk.ui.components.SignedFigure
import com.tape.desk.ui.components.Stat
import com.tape.desk.ui.components.Tag
import com.tape.desk.ui.components.TagStyle
import com.tape.desk.ui.components.Tile
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class JournalViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as TapeApp).container
    val trades: StateFlow<List<JournalEntity>> = c.journal.observe().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun save(draft: JournalDraft, existing: JournalEntity?) {
        val e = draft.toEntity(existing) ?: return
        viewModelScope.launch {
            if (existing == null) {
                val id = c.journal.add(e.symbol, SetupKind.valueOf(e.kind), e.entryTs, e.entry, e.stop, e.target, e.shares, e.note)
                if (e.exit != null) c.journal.close(id, e.exitTs ?: e.entryTs, e.exit, e.exitReason ?: "Manual", e.note)
            } else {
                c.journal.update(e)
            }
            runCatching { c.desk.refreshAll() }
        }
    }

    fun delete(e: JournalEntity) { viewModelScope.launch { c.journal.delete(e); runCatching { c.desk.refreshAll() } } }
}

/** Text-field state for one journal row, so the dialog can validate before saving. */
data class JournalDraft(
    val symbol: String = "",
    val kind: SetupKind = SetupKind.ORB,
    val entryTs: Long = Sessions.nowTs(),
    val entry: String = "",
    val stop: String = "",
    val target: String = "",
    val shares: String = "",
    val exit: String = "",
    val exitReason: String = "",
    val note: String = ""
) {
    fun toEntity(existing: JournalEntity?): JournalEntity? {
        val en = entry.toDoubleOrNull() ?: return null
        val st = stop.toDoubleOrNull() ?: return null
        val tg = target.toDoubleOrNull() ?: return null
        val sh = shares.toIntOrNull() ?: return null
        if (symbol.isBlank() || en <= 0 || st <= 0 || st >= en || sh <= 0) return null
        val ex = exit.trim().toDoubleOrNull()
        val base = existing ?: JournalEntity(
            date = Sessions.dateOf(entryTs).toString(), symbol = symbol.trim().uppercase(), kind = kind.name,
            entryTs = entryTs, entry = en, stop = st, target = tg, shares = sh,
            exitTs = null, exit = null, exitReason = null, note = note, createdAt = System.currentTimeMillis()
        )
        return base.copy(
            symbol = symbol.trim().uppercase(), kind = kind.name, entry = en, stop = st, target = tg, shares = sh,
            exit = ex, exitTs = if (ex != null) (existing?.exitTs ?: Sessions.nowTs()) else null,
            exitReason = if (ex != null) exitReason.ifBlank { "Manual" } else null, note = note.trim()
        )
    }

    companion object {
        fun from(e: JournalEntity) = JournalDraft(
            symbol = e.symbol, kind = runCatching { SetupKind.valueOf(e.kind) }.getOrDefault(SetupKind.ORB), entryTs = e.entryTs,
            entry = Fmt.twoDecimal(e.entry), stop = Fmt.twoDecimal(e.stop), target = Fmt.twoDecimal(e.target), shares = e.shares.toString(),
            exit = e.exit?.let { Fmt.twoDecimal(it) } ?: "", exitReason = e.exitReason ?: "", note = e.note
        )
    }
}

@Composable
fun JournalScreen(vm: JournalViewModel = viewModel()) {
    val trades by vm.trades.collectAsStateWithLifecycle()
    val stats = remember(trades) { JournalRepository.stats(trades) }
    var editing by remember { mutableStateOf<JournalEntity?>(null) }
    var adding by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize()) {
        item { ScreenHeader("Journal", subtitle = "${stats.overall.trades} closed · ${stats.open.size} open · real fills, R against the stop you set") }
        item { StatsBlock(stats) }
        item { Spacer(Modifier.height(Space.sm)) }
        item { SectionLabel("Equity curve", trailing = "cumulative R") }
        item { Box(Modifier.padding(horizontal = Space.lg)) { EquityCurve(stats.equityCurveR.map { it.second }) } }
        if (stats.byKind.isNotEmpty()) {
            item { SectionLabel("By setup") }
            item { Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) { SetupTable(stats.byKind) } }
        }
        item { SectionLabel("Trades", trailing = "${trades.size}") }
        item {
            Box(Modifier.padding(horizontal = Space.lg)) {
                SecondaryButton("Log a trade", modifier = Modifier.fillMaxWidth()) { adding = true }
            }
        }
        if (trades.isEmpty()) {
            item { EmptyState("No trades logged", "Log the fills you actually take. The stats above are computed from these rows and nothing else.") }
        }
        items(trades, key = { it.id }) { e -> TradeRow(e) { editing = e } }
        item { Spacer(Modifier.height(Space.xxl)) }
    }

    if (adding) {
        TradeDialog(JournalDraft(), title = "Log a trade", onDismiss = { adding = false }, onSave = { vm.save(it, null); adding = false })
    }
    editing?.let { e ->
        TradeDialog(
            JournalDraft.from(e), title = "${e.symbol} · ${Fmt.dateShort(e.entryTs)}",
            onDismiss = { editing = null },
            onSave = { vm.save(it, e); editing = null },
            onDelete = { vm.delete(e); editing = null }
        )
    }
}

@Composable
private fun StatsBlock(stats: JournalStats) {
    val o = stats.overall
    Tile(Modifier.padding(horizontal = Space.lg), padding = Space.md) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Stat("Win rate", Fmt.pct(o.winRatePct, 0), Modifier.weight(1f), sub = "${o.wins}W · ${o.losses}L")
            Column(Modifier.weight(1f)) {
                Text("Expectancy", style = TapeType.label01, color = Carbon.textHelper)
                Spacer(Modifier.height(4.dp))
                SignedFigure(Fmt.r(o.expectancyR), o.expectancyR, TapeType.numMedium)
                Text("per trade", style = TapeType.helper01, color = Carbon.textHelper)
            }
            Stat("Profit factor", pf(o.profitFactor), Modifier.weight(1f), sub = "wins ÷ losses")
        }
        Spacer(Modifier.height(Space.lg))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Column(Modifier.weight(1f)) {
                Text("Total", style = TapeType.label01, color = Carbon.textHelper)
                Spacer(Modifier.height(4.dp))
                SignedFigure(if (o.trades == 0) "—" else Fmt.r(o.totalR), if (o.trades == 0) null else o.totalR, TapeType.numMedium)
                SignedFigure(if (o.trades == 0) "no fills yet" else Fmt.signedMoney(o.totalPnl), if (o.trades == 0) null else o.totalPnl, TapeType.helper01)
            }
            Stat("Avg win / loss", "${Fmt.r(o.avgWinR, 1)} / ${Fmt.r(o.avgLossR, 1)}", Modifier.weight(1.3f))
            Stat("Worst streak", if (o.trades == 0) "—" else "${o.maxConsecutiveLosses}", Modifier.weight(0.8f), sub = "losses in a row")
        }
    }
}

private fun pf(x: Double?): String = when {
    x == null -> "—"
    x.isInfinite() -> "∞"
    else -> Fmt.twoDecimal(x)
}

@Composable
private fun SetupTable(rows: List<JournalSummary>) {
    Row(Modifier.fillMaxWidth()) {
        Text("Setup", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(1.6f))
        Text("N", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.5f))
        Text("Win", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.7f))
        Text("Exp R", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.9f))
        Text("Total", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.9f))
    }
    Spacer(Modifier.height(Space.xs))
    Rule()
    rows.forEach { s ->
        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.label, style = TapeType.body01, color = Carbon.textPrimary, modifier = Modifier.weight(1.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${s.trades}", style = TapeType.num, color = Carbon.textSecondary, modifier = Modifier.weight(0.5f))
            Text(Fmt.pct(s.winRatePct, 0), style = TapeType.num, color = Carbon.textSecondary, modifier = Modifier.weight(0.7f))
            SignedFigure(Fmt.r(s.expectancyR), s.expectancyR, TapeType.num, Modifier.weight(0.9f))
            SignedFigure(Fmt.r(s.totalR, 1), s.totalR, TapeType.num, Modifier.weight(0.9f))
        }
        Rule()
    }
}

@Composable
private fun TradeRow(e: JournalEntity, onClick: () -> Unit) {
    val r = JournalRepository.rOf(e)
    val pnl = JournalRepository.pnlOf(e)
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.lg, vertical = Space.md)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(e.symbol, style = TapeType.heading02, color = Carbon.textPrimary)
            Spacer(Modifier.width(Space.sm))
            Tag(runCatching { SetupKind.valueOf(e.kind).short }.getOrDefault(e.kind), TagStyle.GRAY)
            Spacer(Modifier.weight(1f))
            if (e.exit == null) Tag("Open", TagStyle.BLUE) else SignedFigure(Fmt.r(r), r, TapeType.numMedium)
        }
        Spacer(Modifier.height(Space.xs))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${Fmt.dateShort(e.entryTs)} ${Fmt.timeNy(e.entryTs)} · in ${Fmt.price(e.entry)} · stop ${Fmt.price(e.stop)} · ${Fmt.shares(e.shares)} sh" +
                    (e.exit?.let { " · out ${Fmt.price(it)} ${Fmt.timeNy(e.exitTs)}" } ?: ""),
                style = TapeType.code01, color = Carbon.textHelper, modifier = Modifier.weight(1f), maxLines = 2
            )
            if (pnl != null) { Spacer(Modifier.width(Space.sm)); SignedFigure(Fmt.signedMoney(pnl), pnl, TapeType.numSmall) }
        }
        if (e.exitReason != null || e.note.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(listOfNotNull(e.exitReason, e.note.ifBlank { null }).joinToString(" · "), style = TapeType.helper01, color = Carbon.textHelper, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Rule()
}

/** The one dialog for logging, editing and closing a journal row. */
@Composable
fun TradeDialog(
    initial: JournalDraft,
    title: String,
    onDismiss: () -> Unit,
    onSave: (JournalDraft) -> Unit,
    onDelete: (() -> Unit)? = null,
    lockSymbol: Boolean = false
) {
    var d by remember { mutableStateOf(initial) }
    val valid = d.toEntity(null) != null
    val riskPerShare = (d.entry.toDoubleOrNull() ?: 0.0) - (d.stop.toDoubleOrNull() ?: 0.0)
    val sh = d.shares.toIntOrNull() ?: 0
    val exitR = d.exit.toDoubleOrNull()?.let { x -> d.entry.toDoubleOrNull()?.let { en -> d.stop.toDoubleOrNull()?.let { st -> Risk.r(en, st, x) } } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(Space.lg)
                .background(Carbon.layer01)
                .padding(Space.lg)
                .verticalScroll(rememberScrollState())
        ) {
            Text(title, style = TapeType.heading03, color = Carbon.textPrimary)
            Spacer(Modifier.height(Space.lg))
            Field("Symbol", d.symbol, { d = d.copy(symbol = it.uppercase()) }, enabled = !lockSymbol)
            Spacer(Modifier.height(Space.md))
            Text("Setup", style = TapeType.label01, color = Carbon.textHelper)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                SetupKind.values().forEach { k ->
                    Box(Modifier.clickable { d = d.copy(kind = k) }) { Tag(k.short, if (d.kind == k) TagStyle.BLUE else TagStyle.OUTLINE) }
                }
            }
            Spacer(Modifier.height(Space.md))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                Field("Entry", d.entry, { d = d.copy(entry = it) }, Modifier.weight(1f), numeric = true)
                Field("Stop", d.stop, { d = d.copy(stop = it) }, Modifier.weight(1f), numeric = true)
            }
            Spacer(Modifier.height(Space.md))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                Field("Target", d.target, { d = d.copy(target = it) }, Modifier.weight(1f), numeric = true)
                Field("Shares", d.shares, { d = d.copy(shares = it.filter { c -> c.isDigit() }) }, Modifier.weight(1f), numeric = true)
            }
            if (riskPerShare > 0 && sh > 0) {
                Spacer(Modifier.height(Space.sm))
                Text("Risk ${Fmt.money(riskPerShare * sh)} · ${Fmt.money(riskPerShare, 2)} a share · cost ${Fmt.money((d.entry.toDoubleOrNull() ?: 0.0) * sh)}", style = TapeType.helper01, color = Carbon.textHelper)
            }
            Spacer(Modifier.height(Space.lg))
            Rule()
            Spacer(Modifier.height(Space.lg))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                Field("Exit (blank = open)", d.exit, { d = d.copy(exit = it) }, Modifier.weight(1f), numeric = true)
                Column(Modifier.weight(1f)) {
                    Text("Result", style = TapeType.label01, color = Carbon.textHelper)
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.height(56.dp), contentAlignment = Alignment.CenterStart) {
                        SignedFigure(if (exitR == null) "—" else Fmt.r(exitR), exitR, TapeType.numLarge)
                    }
                }
            }
            Spacer(Modifier.height(Space.md))
            Text("Exit reason", style = TapeType.label01, color = Carbon.textHelper)
            Spacer(Modifier.height(6.dp))
            Segmented(
                listOf("Stop hit" to "Stop", "Target hit" to "Target", "Trailing stop" to "Trail", "Time exit" to "Time", "Manual" to "Manual"),
                d.exitReason.ifBlank { "Manual" }, { d = d.copy(exitReason = it) }
            )
            Spacer(Modifier.height(Space.md))
            Field("Note", d.note, { d = d.copy(note = it) }, singleLine = false, placeholder = "What you saw, what you did")
            Spacer(Modifier.height(Space.lg))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                PrimaryButton("Save", Modifier.weight(1f), enabled = valid) { onSave(d) }
                SecondaryButton("Cancel", Modifier.weight(1f), onClick = onDismiss)
            }
            if (onDelete != null) {
                Spacer(Modifier.height(Space.sm))
                GhostButton("Delete this trade", danger = true, onClick = onDelete)
            }
        }
    }
}


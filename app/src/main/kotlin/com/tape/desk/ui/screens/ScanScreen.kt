package com.tape.desk.ui.screens

import android.app.Application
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.tape.desk.data.repo.Gapper
import com.tape.desk.data.repo.ScanResult
import com.tape.desk.data.repo.WatchRepository
import com.tape.desk.ui.components.EmptyState
import com.tape.desk.ui.components.GhostButton
import com.tape.desk.ui.components.InlineNotice
import com.tape.desk.ui.components.NoticeKind
import com.tape.desk.ui.components.PrimaryButton
import com.tape.desk.ui.components.Rule
import com.tape.desk.ui.components.ScreenHeader
import com.tape.desk.ui.components.SectionLabel
import com.tape.desk.ui.components.SignedFigure
import com.tape.desk.ui.components.Tag
import com.tape.desk.ui.components.TagStyle
import com.tape.desk.ui.components.Tile
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ScanViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as TapeApp).container
    val result: StateFlow<ScanResult?> = c.scan.last
    val loading = MutableStateFlow(false)
    val notice = MutableStateFlow<String?>(null)
    val onDesk: StateFlow<Set<String>> = c.watch.observe().map { list -> list.map { it.symbol }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val minGap: Double get() = c.settings.config.value.minGapPct

    fun scan() {
        if (loading.value) return
        viewModelScope.launch {
            loading.value = true
            runCatching { c.scan.scan(c.settings.config.value.minGapPct) }
            loading.value = false
        }
    }

    fun add(g: Gapper) {
        viewModelScope.launch {
            val ok = c.watch.add(g.symbol, g.name)
            notice.value = if (ok) null else "The desk holds ${WatchRepository.MAX_SYMBOLS} names — remove one first"
            if (ok) runCatching { c.desk.refreshAll() }
        }
    }
}

@Composable
fun ScanScreen(onOpen: (String) -> Unit, vm: ScanViewModel = viewModel()) {
    val result by vm.result.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val onDesk by vm.onDesk.collectAsStateWithLifecycle()

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                "Scan",
                subtitle = result?.let { "Gaps ≥ ${Fmt.pct(it.minGapPct)} · ${if (it.preMarketRead) "pre-market price vs last close" else "today's open vs yesterday's close"} · scanned ${Fmt.timeNy(it.fetchedAt)} ET" }
                    ?: "Gaps ≥ ${Fmt.pct(vm.minGap)} from Yahoo's gainers and most-active screens"
            )
        }
        item {
            Box(Modifier.padding(horizontal = Space.lg)) {
                PrimaryButton(if (loading) "Scanning…" else "Scan gappers", enabled = !loading, modifier = Modifier.fillMaxWidth()) { vm.scan() }
            }
        }
        val err = result?.error
        if (err != null) {
            item { Box(Modifier.padding(Space.lg)) { InlineNotice(NoticeKind.WARNING, err) } }
        }
        if (notice != null) {
            item { Box(Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) { InlineNotice(NoticeKind.WARNING, notice!!) } }
        }
        val r = result
        if (r == null) {
            item {
                EmptyState(
                    "No scan yet",
                    "Best run from 7:00 ET. Names are ranked by gap and the top 15 are enriched with their own pre-market volume, high and low. Nothing here is a recommendation — it is the list of what is moving."
                )
            }
        } else if (r.rows.isEmpty()) {
            item { EmptyState("No gappers over ${Fmt.pct(r.minGapPct)}", "Lower the minimum gap in Setup, or scan again closer to the open.") }
        } else {
            item { SectionLabel("Gappers", trailing = "${r.rows.size} names") }
            items(r.rows, key = { it.symbol }) { g -> GapperRow(g, g.symbol in onDesk, onOpen = { onOpen(g.symbol) }, onAdd = { vm.add(g) }) }
            item {
                Tile(Modifier.padding(Space.lg), padding = Space.md) {
                    Text("How to read this", style = TapeType.heading01, color = Carbon.textPrimary)
                    Spacer(Modifier.height(Space.xs))
                    Text(
                        "Before the open, gap is the latest pre-market print against the last regular close, from Yahoo's own pre-market fields. After the open it is today's open against yesterday's close. Yahoo's chart feed carries no pre-market volume, so none is shown — the pre-market range comes from the 1-minute prints. Add a name to the desk to have the Gap and go and ORB plans measured on it live.",
                        style = TapeType.body01, color = Carbon.textSecondary
                    )
                }
            }
        }
        item { Spacer(Modifier.height(Space.xxl)) }
    }
}

@Composable
private fun GapperRow(g: Gapper, onDesk: Boolean, onOpen: () -> Unit, onAdd: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = Space.lg, vertical = Space.md)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(g.symbol, style = TapeType.heading02, color = Carbon.textPrimary)
                    Spacer(Modifier.width(Space.sm))
                    if (g.delayedByMinutes > 0) Tag("${g.delayedByMinutes}m delayed", TagStyle.WARM)
                }
                Text(g.name.ifBlank { g.exchange }, style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                SignedFigure(Fmt.signedPct(g.gapPct), g.gapPct, TapeType.numMedium)
                Text("${Fmt.price(g.reference)} vs ${Fmt.price(g.previousClose)}", style = TapeType.code01, color = Carbon.textHelper)
            }
        }
        Spacer(Modifier.height(Space.sm))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Cell("Pre-market range", if (g.preLow != null && g.preHigh != null) "${Fmt.price(g.preLow)}–${Fmt.price(g.preHigh)}" else "—", if (g.preBars > 0) "${g.preBars} one-minute prints" else "not enriched", Modifier.weight(1.5f))
            Cell(if (g.lastPrice != null) "Last" else "Avg vol", if (g.lastPrice != null) Fmt.price(g.lastPrice) else Fmt.volume(g.avgVolume3m), if (g.lastPrice != null) "avg vol ${Fmt.volume(g.avgVolume3m)}" else g.marketCap?.let { cap(it) }, Modifier.weight(1f))
        }
        Spacer(Modifier.height(Space.xs))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            if (onDesk) Tag("On desk", TagStyle.GREEN) else GhostButton("Add to desk", onClick = onAdd)
        }
    }
    Rule()
}

@Composable
private fun Cell(label: String, value: String, sub: String?, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = TapeType.label01, color = Carbon.textHelper)
        Spacer(Modifier.height(2.dp))
        Text(value, style = TapeType.num, color = Carbon.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (sub != null) Text(sub, style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun cap(v: Double): String = when {
    v >= 1e12 -> "${Fmt.oneDecimal(v / 1e12)}T cap"
    v >= 1e9 -> "${Fmt.oneDecimal(v / 1e9)}B cap"
    v >= 1e6 -> "${Fmt.oneDecimal(v / 1e6)}M cap"
    else -> "—"
}

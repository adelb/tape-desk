package com.tape.desk.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tape.desk.core.Fmt
import com.tape.desk.engine.HistoryFrame
import com.tape.desk.engine.HistoryRead
import com.tape.desk.engine.SessionRow
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType

private const val TABLE_PREVIEW_ROWS = 10

/**
 * The daily backdrop of one name: the backdrop tag and tally, the summary
 * line, the window's figures, every finding with its lean, and where the
 * numbers came from. Same grammar as [AnalysisBlock], so the two reads sit
 * together on the symbol screen.
 */
@Composable
fun PerformanceBlock(h: HistoryFrame?, read: HistoryRead?, modifier: Modifier = Modifier) {
    Tile(modifier, padding = Space.md) {
        if (h == null || read == null) {
            Text(
                "No daily history for this name yet. The backdrop needs at least five daily bars; it rebuilds every poll from Yahoo's daily bars with today's session live.",
                style = TapeType.body01, color = Carbon.textSecondary
            )
            return@Tile
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tag(read.backdrop.label, backdropStyle(read.backdrop))
            Spacer(Modifier.width(Space.sm))
            Text("${read.forVotes} for · ${read.againstVotes} against", style = TapeType.code01, color = Carbon.textHelper, modifier = Modifier.weight(1f))
            Text("${read.sessions} sessions", style = TapeType.code01, color = Carbon.textHelper)
        }
        Spacer(Modifier.height(Space.sm))
        Text(read.summary, style = TapeType.body01, color = Carbon.textPrimary)
        Spacer(Modifier.height(Space.md))

        // Strip 1: the window's return, against the benchmark, and where the print sits under the high.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            FigureCell(
                label = "${read.sessions} sessions",
                value = { SignedFigure(Fmt.signedPct(read.returnPct), read.returnPct, TapeType.numLarge) },
                sub = "${Fmt.dateCompact(read.from)} – ${Fmt.dateCompact(read.to)}",
                modifier = Modifier.weight(1f)
            )
            FigureCell(
                label = "vs ${read.benchmarkName}",
                value = { SignedFigure(Fmt.signedPct(read.relativePct), read.relativePct, TapeType.numMedium) },
                sub = if (read.benchmarkReturnPct.isNaN()) "no read" else "${read.benchmarkName} ${Fmt.signedPct(read.benchmarkReturnPct)}",
                modifier = Modifier.weight(1f)
            )
            FigureCell(
                label = "From high",
                value = { SignedFigure(Fmt.signedPct(h.fromHighPct), h.fromHighPct, TapeType.numMedium) },
                sub = "${Fmt.price(h.high)} · ${Fmt.dateCompact(h.highDate)}",
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(Space.md))

        // Strip 2: the split of the days, the extremes, and how much a normal day moves.
        val streak = h.streak
        val streakText = when {
            streak > 1 -> "$streak-day up streak"
            streak < -1 -> "${-streak}-day down streak"
            else -> "no streak"
        }
        val best = h.bestDay
        val worst = h.worstDay
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
            Stat("Up / down", "${h.upDays} / ${h.downDays}", Modifier.weight(1f), sub = streakText)
            FigureCell(
                label = "Best day",
                value = { SignedFigure(Fmt.signedPct(best?.changePct), best?.changePct, TapeType.numMedium) },
                sub = best?.let { Fmt.dateCompact(it.date) } ?: "—",
                modifier = Modifier.weight(1f)
            )
            FigureCell(
                label = "Worst day",
                value = { SignedFigure(Fmt.signedPct(worst?.changePct), worst?.changePct, TapeType.numMedium) },
                sub = worst?.let { Fmt.dateCompact(it.date) } ?: "—",
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(Space.md))
        Stat("Daily ATR", Fmt.price(h.dailyAtr), sub = "${Fmt.pct(h.atrPct)} of price · range ${Fmt.pct(h.avgRangePct)}")
        Spacer(Modifier.height(Space.md))
        Rule()
        read.findings.forEach { FindingLine(it.lens.label, it.tone, it.text) }
        Spacer(Modifier.height(Space.md))
        Text(read.basis, style = TapeType.code01, color = Carbon.textHelper)
    }
}

/** Label over a signed mono figure, with a helper line — the [Stat] shape for figures whose colour follows their sign. */
@Composable
private fun FigureCell(label: String, value: @Composable () -> Unit, sub: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = TapeType.label01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        value()
        Spacer(Modifier.height(2.dp))
        Text(sub, style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The window's sessions, newest first: close, day, gap, range as a share of
 * the previous close, and volume against the twenty sessions before it.
 * Ten rows by default, the whole window on request.
 */
@Composable
fun SessionsTable(h: HistoryFrame, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val total = h.sessions
    val rows: List<Pair<Int, SessionRow>> = h.windowRows
        .mapIndexed { pos, row -> (h.windowStart + pos) to row }
        .reversed()
        .let { if (expanded) it else it.take(TABLE_PREVIEW_ROWS) }

    Column(modifier.fillMaxWidth().background(Carbon.layer01).padding(horizontal = Space.md)) {
        Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Date", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(1.1f))
            Text("Close", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
            Text("Day", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End)
            Text("Gap", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End)
            Text("Range", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End)
            Text("Vol", style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.weight(0.7f), textAlign = TextAlign.End)
        }
        Rule()
        if (rows.isEmpty()) {
            Text("No sessions in the window.", style = TapeType.body01, color = Carbon.textHelper, modifier = Modifier.padding(vertical = Space.md))
        }
        rows.forEach { (index, row) -> SessionLine(row, h.volumeRatio[index]) }
        if (total > TABLE_PREVIEW_ROWS) {
            GhostButton(if (expanded) "Show the last $TABLE_PREVIEW_ROWS" else "Show all $total sessions") { expanded = !expanded }
        }
    }
}

@Composable
private fun SessionLine(row: SessionRow, volumeRatio: Double) {
    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1.1f), verticalAlignment = Alignment.CenterVertically) {
            Text(Fmt.dateCompact(row.date), style = TapeType.code01, color = Carbon.textSecondary, maxLines = 1)
            if (row.live) Text(" · live", style = TapeType.code01, color = Carbon.warning, maxLines = 1)
        }
        Text(Fmt.price(row.close), style = TapeType.numSmall, color = Carbon.textPrimary, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End, maxLines = 1)
        SignedCell(Fmt.signedPct(row.changePct), row.changePct, Modifier.weight(0.8f))
        SignedCell(Fmt.signedPct(row.gapPct), row.gapPct, Modifier.weight(0.8f))
        Text(Fmt.pct(row.rangePct), style = TapeType.numSmall, color = Carbon.textHelper, modifier = Modifier.weight(0.8f), textAlign = TextAlign.End, maxLines = 1)
        Text(
            Fmt.ratio(volumeRatio), style = TapeType.numSmall,
            color = if (!volumeRatio.isNaN() && volumeRatio >= 1.5) Carbon.success else Carbon.textSecondary,
            modifier = Modifier.weight(0.7f), textAlign = TextAlign.End, maxLines = 1
        )
    }
    Rule()
}

/** A signed mono figure right-aligned inside its column: [SignedFigure] has no textAlign, so the cell is an end-aligned box. */
@Composable
private fun SignedCell(text: String, value: Double?, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.CenterEnd) {
        SignedFigure(text, value, TapeType.numSmall)
    }
}

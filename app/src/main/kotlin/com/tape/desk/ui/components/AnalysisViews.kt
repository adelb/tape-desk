package com.tape.desk.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tape.desk.core.Fmt
import com.tape.desk.data.remote.Headline
import com.tape.desk.engine.Analysis
import com.tape.desk.engine.Backdrop
import com.tape.desk.engine.Bias
import com.tape.desk.engine.Finding
import com.tape.desk.engine.LevelMark
import com.tape.desk.engine.NearestSetup
import com.tape.desk.engine.SetupStats
import com.tape.desk.engine.SetupStatus
import com.tape.desk.engine.Tone
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType

fun biasStyle(b: Bias): TagStyle = when (b) {
    Bias.CONSTRUCTIVE -> TagStyle.GREEN
    Bias.DEFENSIVE -> TagStyle.RED
    Bias.NEUTRAL -> TagStyle.WARM
    Bias.NO_READ -> TagStyle.GRAY
}

fun biasTone(b: Bias): Color = when (b) {
    Bias.CONSTRUCTIVE -> Carbon.success
    Bias.DEFENSIVE -> Carbon.error
    Bias.NEUTRAL -> Carbon.textSecondary
    Bias.NO_READ -> Carbon.textHelper
}

fun backdropStyle(b: Backdrop): TagStyle = when (b) {
    Backdrop.TAILWIND -> TagStyle.GREEN
    Backdrop.HEADWIND -> TagStyle.RED
    Backdrop.NEUTRAL -> TagStyle.WARM
    Backdrop.NO_READ -> TagStyle.GRAY
}

fun backdropTone(b: Backdrop): Color = when (b) {
    Backdrop.TAILWIND -> Carbon.success
    Backdrop.HEADWIND -> Carbon.error
    Backdrop.NEUTRAL -> Carbon.textSecondary
    Backdrop.NO_READ -> Carbon.textHelper
}

private val LABEL_WIDTH = 76.dp
private val TONE_WIDTH = 64.dp
private const val DAY_S = 86_400L

/**
 * The live read of one name: bias and tally, the summary line, every finding
 * with its lean, the levels around the print, the nearest setup (with the
 * replay's numbers for it when a replay has run), what flips the read, and
 * the headline picture. Everything shown is stamped with where it came from.
 */
@Composable
fun AnalysisBlock(
    a: Analysis?,
    evidence: SetupStats?,
    headlines: List<Headline>?,
    now: Long,
    modifier: Modifier = Modifier
) {
    Tile(modifier, padding = Space.md) {
        if (a == null) {
            Text(
                "No read yet. The analysis starts with the first pre-market print after 4:00 ET and rebuilds every poll from the session's bars, the levels, the volume baseline and the market context.",
                style = TapeType.body01, color = Carbon.textSecondary
            )
            return@Tile
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tag(a.bias.label, biasStyle(a.bias))
            Spacer(Modifier.width(Space.sm))
            Text("${a.forVotes} for · ${a.againstVotes} against", style = TapeType.code01, color = Carbon.textHelper, modifier = Modifier.weight(1f))
            Text("at ${Fmt.price(a.price)}", style = TapeType.code01, color = Carbon.textHelper)
        }
        Spacer(Modifier.height(Space.sm))
        Text(a.summary, style = TapeType.body01, color = Carbon.textPrimary)
        Spacer(Modifier.height(Space.md))
        Rule()
        a.findings.forEach { FindingRow(it) }
        Spacer(Modifier.height(Space.md))
        LadderLine("Overhead", a.above)
        Spacer(Modifier.height(Space.xs))
        LadderLine("Underfoot", a.below)
        a.nearest?.let { n ->
            Spacer(Modifier.height(Space.md))
            Rule()
            Spacer(Modifier.height(Space.md))
            NearestRow(n, evidence)
        }
        a.flipsOn?.let {
            Spacer(Modifier.height(Space.md))
            LabelledLine("Flips on", it)
        }
        Spacer(Modifier.height(Space.md))
        LabelledLine("Catalyst", catalystLine(headlines, now))
        Spacer(Modifier.height(Space.md))
        Text(a.basis, style = TapeType.code01, color = Carbon.textHelper)
    }
}

@Composable
private fun FindingRow(f: Finding) = FindingLine(f.lens.label, f.tone, f.text)

/** One measured fact: its lens on the left, the text, and which way it leans on the right. Shared by every read the desk shows. */
@Composable
fun FindingLine(label: String, tone: Tone, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), verticalAlignment = Alignment.Top) {
        Text(label, style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.width(LABEL_WIDTH).padding(top = 1.dp))
        Text(text, style = TapeType.bodyCompact01, color = Carbon.textSecondary, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(Space.sm))
        val (word, color) = when (tone) {
            Tone.FOR -> "for" to Carbon.success
            Tone.AGAINST -> "against" to Carbon.error
            Tone.NOTE -> "note" to Carbon.textHelper
        }
        Text(word, style = TapeType.code01, color = color, modifier = Modifier.width(TONE_WIDTH).padding(top = 1.dp), textAlign = TextAlign.End, maxLines = 1, softWrap = false)
    }
    Rule()
}

/** The measured levels on one side of the print, nearest first, one rung per line. */
@Composable
private fun LadderLine(label: String, marks: List<LevelMark>) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.width(LABEL_WIDTH).padding(top = 1.dp))
        Column(Modifier.weight(1f)) {
            if (marks.isEmpty()) Text("nothing measured", style = TapeType.code01, color = Carbon.textHelper)
            marks.forEach { m ->
                Row(Modifier.fillMaxWidth()) {
                    Text(m.name, style = TapeType.code01, color = Carbon.textSecondary, modifier = Modifier.weight(1f), maxLines = 1)
                    Text(Fmt.price(m.price), style = TapeType.code01, color = Carbon.textPrimary, textAlign = TextAlign.End)
                    Text(Fmt.signedPct(m.pct), style = TapeType.code01, color = Carbon.textHelper, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
                }
            }
        }
    }
}

@Composable
private fun LabelledLine(label: String, text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, style = TapeType.label01, color = Carbon.textHelper, modifier = Modifier.width(LABEL_WIDTH).padding(top = 2.dp))
        Text(text, style = TapeType.bodyCompact01, color = Carbon.textSecondary, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun NearestRow(n: NearestSetup, stats: SetupStats?) {
    Column(Modifier.fillMaxWidth()) {
        Text("Nearest setup", style = TapeType.label01, color = Carbon.textHelper)
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(n.kind.label, style = TapeType.heading01, color = Carbon.textPrimary, modifier = Modifier.weight(1f))
            val armed = n.status is SetupStatus.Armed
            Tag(
                when (n.status) {
                    is SetupStatus.Armed -> "Armed"
                    is SetupStatus.Blocked -> "Blocked"
                    is SetupStatus.Waiting -> "Waiting"
                    is SetupStatus.Done -> "Done"
                },
                if (armed) TagStyle.BLUE else if (n.status is SetupStatus.Blocked) TagStyle.WARM else TagStyle.OUTLINE
            )
        }
        val pct = n.pct
        val level = n.level
        if (pct != null && level != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                "${Fmt.price(level)} · " + (if (pct >= 0.0) "${Fmt.pct(pct)} overhead" else "${Fmt.pct(-pct)} underfoot"),
                style = TapeType.num, color = if (pct >= 0.0) Carbon.link else Carbon.textSecondary
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(n.status.text, style = TapeType.bodyCompact01, color = Carbon.textSecondary)
        if (stats != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                if (stats.entries > 0) "Replay: ${stats.entries} trades · ${Fmt.pct(stats.hitRatePct, 0)} hit · ${Fmt.r(stats.expectancyR)} per trade over ${stats.sessions} sessions"
                else "Replay: no ${n.kind.short} trades in the last ${stats.sessions} sessions",
                style = TapeType.helper01, color = Carbon.textHelper
            )
        }
    }
}

private fun catalystLine(headlines: List<Headline>?, now: Long): String {
    if (headlines == null) return "Headlines loading…"
    if (headlines.isEmpty()) return "No headlines attached to this symbol"
    val recent = headlines.filter { now - it.publishedTs <= DAY_S }
    if (recent.isEmpty()) return "No headlines in the last 24h · latest ${Fmt.age(headlines.first().publishedTs, now)} ago"
    val latest = recent.first()
    val n = recent.size
    return "$n headline${if (n == 1) "" else "s"} in the last 24h · ${Fmt.age(latest.publishedTs, now)} ago: ${latest.title}"
}

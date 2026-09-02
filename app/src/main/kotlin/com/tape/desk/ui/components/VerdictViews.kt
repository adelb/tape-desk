package com.tape.desk.ui.components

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tape.desk.core.Fmt
import com.tape.desk.engine.Action
import com.tape.desk.engine.BuyPlan
import com.tape.desk.engine.Confidence
import com.tape.desk.engine.SellPlan
import com.tape.desk.engine.Verdict
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType

/** The tag colour of an action, the same on the desk rows and the verdict card. */
fun actionStyle(a: Action): TagStyle = when (a) {
    Action.BUY, Action.TAKE_PROFIT -> TagStyle.GREEN
    Action.BUY_STOP -> TagStyle.BLUE
    Action.HOLD -> TagStyle.TEAL
    Action.WAIT -> TagStyle.WARM
    Action.STAND_ASIDE -> TagStyle.GRAY
    Action.SELL -> TagStyle.RED
}

/** The text tone of an action word: the tag's foreground, on the ground. */
fun actionTone(a: Action): Color = when (a) {
    Action.BUY, Action.TAKE_PROFIT -> Carbon.success
    Action.BUY_STOP -> Carbon.link
    Action.HOLD -> Carbon.tagTealFg
    Action.WAIT -> Carbon.warning
    Action.SELL -> Carbon.error
    Action.STAND_ASIDE -> Carbon.textSecondary
}

fun confidenceTone(c: Confidence): Color = when (c) {
    Confidence.HIGH -> Carbon.success
    Confidence.MEDIUM -> Carbon.warning
    Confidence.LOW -> Carbon.textHelper
}

private fun confidenceStyle(c: Confidence): TagStyle = when (c) {
    Confidence.HIGH -> TagStyle.GREEN
    Confidence.MEDIUM -> TagStyle.WARM
    Confidence.LOW -> TagStyle.GRAY
}

/**
 * The desk's order ticket for one name: what to do now, at what price, with
 * what stop, target and size, how the position gets sold, and the measured
 * reasons behind it. Rebuilt every poll from the live analysis, the
 * 30-session backdrop, the armed plans and the replay.
 */
@Composable
fun VerdictCard(v: Verdict?, now: Long, modifier: Modifier = Modifier) {
    Tile(modifier, padding = Space.md, bordered = true) {
        if (v == null) {
            Text(
                "No verdict until the name prints — the playbook reads the live analysis, the 30-session backdrop, the armed plans and the replay every poll.",
                style = TapeType.body01, color = Carbon.textSecondary
            )
            return@Tile
        }

        // The action, its confidence, and the print it was read at.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(v.action.label, style = TapeType.heading03, color = actionTone(v.action), modifier = Modifier.weight(1f))
            Tag("${v.confidence.label} confidence", confidenceStyle(v.confidence))
        }
        Spacer(Modifier.height(2.dp))
        val age = if (now - v.ts > 180L) " · ${Fmt.age(v.ts, now)} old" else ""
        Text("at ${Fmt.price(v.price)} · ${Fmt.timeNySeconds(v.ts)} ET$age", style = TapeType.code01, color = Carbon.textHelper)
        Spacer(Modifier.height(Space.sm))
        Text(v.headline, style = TapeType.body01, color = Carbon.textPrimary)

        v.buy?.let { b ->
            Spacer(Modifier.height(Space.md))
            BuyStrip(b)
        }
        v.sell?.let { s ->
            Spacer(Modifier.height(Space.md))
            SellBlock(s)
        }

        Spacer(Modifier.height(Space.md))
        Rule()
        Spacer(Modifier.height(Space.md))
        Text("Why", style = TapeType.labelStrong, color = Carbon.textHelper)
        Spacer(Modifier.height(Space.xs))
        if (v.why.isEmpty()) Bullet("No measured reasons yet")
        v.why.forEach { Bullet(it) }

        if (v.conditions.isNotEmpty()) {
            Spacer(Modifier.height(Space.md))
            val label = when (v.action) {
                Action.WAIT, Action.STAND_ASIDE -> "What must happen"
                else -> "What flips it"
            }
            Text(label, style = TapeType.labelStrong, color = Carbon.textHelper)
            Spacer(Modifier.height(Space.xs))
            v.conditions.forEach { Bullet(it) }
        }

        Spacer(Modifier.height(Space.md))
        Text(v.basis, style = TapeType.code01, color = Carbon.textHelper)
    }
}

/** Buy, stop and target with the size line under them. */
@Composable
private fun BuyStrip(b: BuyPlan) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
        Stat("Buy", Fmt.price(b.entry), Modifier.weight(1f), tone = Carbon.link, sub = b.entryText)
        Stat("Stop", Fmt.price(b.stop), Modifier.weight(1f), tone = Carbon.error, sub = "−${Fmt.pct(b.riskPct)}")
        Stat("Target", Fmt.price(b.target), Modifier.weight(1f), tone = Carbon.success, sub = "${Fmt.oneDecimal(b.rewardRisk)}R")
    }
    Spacer(Modifier.height(Space.sm))
    Text(
        if (b.shares > 0) "${Fmt.shares(b.shares)} shares · cost ${Fmt.money(b.cost)} · risk ${Fmt.money(b.riskDollars)} · good until ${Fmt.timeNy(b.expiresTs)} ET"
        else "Size 0 — ${b.sizingNote ?: "the stop is too wide for the risk budget"}",
        style = TapeType.helper01, color = Carbon.textHelper
    )
}

/** Every rule that sells the position, as key/value lines. */
@Composable
private fun SellBlock(s: SellPlan) {
    Text("How it gets sold", style = TapeType.labelStrong, color = Carbon.textHelper)
    Spacer(Modifier.height(Space.xs))
    KeyRow("Stop", Fmt.price(s.stop), tone = Carbon.error, note = "−${Fmt.pct(s.stopPct)} from the print")
    KeyRow("Target", Fmt.price(s.target), tone = Carbon.success)
    s.partialAt?.let { KeyRow("Half off", Fmt.price(it), note = "sell half of the position there") }
    s.breakevenAt?.let { KeyRow("Stop to breakeven", Fmt.price(it), note = "stop moves to the entry there") }
    TrailLine(s.trail)
    s.vwapExit?.let { KeyRow("VWAP exit", Fmt.price(it), note = "on a 5-minute close under it") }
    KeyRow("Flat by", s.flatBy.toString(), note = "time exit", divider = false)
}

/** The trail rule is a sentence, so it gets a text row in the KeyRow rhythm rather than a mono value. */
@Composable
private fun TrailLine(trail: String) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = Space.sm), verticalAlignment = Alignment.Top) {
            Text("Trail", style = TapeType.body01, color = Carbon.textSecondary, modifier = Modifier.width(72.dp))
            Text(trail, style = TapeType.bodyCompact01, color = Carbon.textPrimary, modifier = Modifier.weight(1f))
        }
        Rule()
    }
}

@Composable
private fun Bullet(text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text("•", style = TapeType.bodyCompact01, color = Carbon.textHelper, modifier = Modifier.width(16.dp))
        Text(text, style = TapeType.bodyCompact01, color = Carbon.textSecondary, modifier = Modifier.weight(1f), overflow = TextOverflow.Ellipsis)
    }
}

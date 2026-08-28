package com.tape.desk.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.tape.desk.BuildConfig
import com.tape.desk.TapeApp
import com.tape.desk.core.Fmt
import com.tape.desk.data.repo.Prefs
import com.tape.desk.engine.BacktestResult
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.SetupKind
import com.tape.desk.engine.TrailStyle
import com.tape.desk.service.DeskService
import com.tape.desk.ui.components.Field
import com.tape.desk.ui.components.ScreenHeader
import com.tape.desk.ui.components.SectionLabel
import com.tape.desk.ui.components.Segmented
import com.tape.desk.ui.components.Tile
import com.tape.desk.ui.components.ToggleRow
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.LocalTime

class SetupViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as TapeApp).container
    val config: StateFlow<DeskConfig> = c.settings.config
    val prefs: StateFlow<Prefs> = c.settings.prefs

    fun update(change: (DeskConfig) -> DeskConfig) {
        viewModelScope.launch { c.settings.saveConfig(change(config.value)) }
    }

    fun updatePrefs(change: (Prefs) -> Prefs) {
        viewModelScope.launch {
            val next = change(prefs.value)
            c.settings.savePrefs(next)
            if (next.liveDesk != prefs.value.liveDesk) {
                if (next.liveDesk) DeskService.start(getApplication()) else DeskService.stop(getApplication())
            }
        }
    }
}

@Composable
fun SetupScreen(vm: SetupViewModel) {
    val cfg by vm.config.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Setup", subtitle = "Every rule the desk trades by. Changes apply on the next poll and to every replay.")

        SectionLabel("Account")
        Tile(Modifier.padding(horizontal = Space.lg)) {
            NumberField("Account size", cfg.accountSize, { vm.update { c -> c.copy(accountSize = it) } }, helper = "Cash available for day trades", decimals = 0)
            Spacer(Modifier.height(Space.md))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                NumberField("Risk per trade %", cfg.riskPerTradePct, { vm.update { c -> c.copy(riskPerTradePct = it) } }, Modifier.weight(1f), helper = "= ${Fmt.money(cfg.riskDollars)} a trade")
                NumberField("Max position %", cfg.maxPositionPct, { vm.update { c -> c.copy(maxPositionPct = it) } }, Modifier.weight(1f), helper = "of the account, cash cap", decimals = 0)
            }
        }

        SectionLabel("Daily rails")
        Tile(Modifier.padding(horizontal = Space.lg)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                NumberField("Max trades a day", cfg.maxTradesPerDay.toDouble(), { vm.update { c -> c.copy(maxTradesPerDay = it.toInt()) } }, Modifier.weight(1f), decimals = 0)
                NumberField("Stop for the day at −R", cfg.dailyLossLimitR, { vm.update { c -> c.copy(dailyLossLimitR = it) } }, Modifier.weight(1f), helper = "realized, from the journal")
            }
            Spacer(Modifier.height(Space.md))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                TimeField("No entries after", cfg.noEntriesAfter, { vm.update { c -> c.copy(noEntriesAfter = it) } }, Modifier.weight(1f))
                TimeField("Flat by", cfg.flatBy, { vm.update { c -> c.copy(flatBy = it) } }, Modifier.weight(1f))
            }
        }
        ToggleRow("Skip lunch", cfg.avoidLunch, { vm.update { c -> c.copy(avoidLunch = it) } }, helper = "No new entries 11:30–13:30 ET")
        ToggleRow("Only when the market is risk-on", cfg.requireMarketRiskOn, { vm.update { c -> c.copy(requireMarketRiskOn = it) } }, helper = "Shown on the desk; plans still arm, the banner says to wait")

        SectionLabel("Setups")
        SetupKind.values().forEach { k ->
            ToggleRow(
                k.label, k in cfg.enabledSetups,
                { on -> vm.update { c -> c.copy(enabledSetups = if (on) c.enabledSetups + k else c.enabledSetups - k) } },
                helper = k.description
            )
        }

        SectionLabel("Entry rules")
        Tile(Modifier.padding(horizontal = Space.lg)) {
            Text("Opening range", style = TapeType.label01, color = Carbon.textHelper)
            Spacer(Modifier.height(6.dp))
            Segmented(listOf(5 to "5 min", 15 to "15 min", 30 to "30 min"), cfg.openingRangeMinutes, { vm.update { c -> c.copy(openingRangeMinutes = it) } })
            Spacer(Modifier.height(Space.md))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                NumberField("Min relative volume ×", cfg.minRelVolume, { vm.update { c -> c.copy(minRelVolume = it) } }, Modifier.weight(1f), helper = "vs the same minute of the last 20 sessions")
                NumberField("Min gap %", cfg.minGapPct, { vm.update { c -> c.copy(minGapPct = it) } }, Modifier.weight(1f), helper = "for Gap and go and the scan")
            }
            Spacer(Modifier.height(Space.md))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                NumberField("Max stop distance %", cfg.maxStopPct, { vm.update { c -> c.copy(maxStopPct = it) } }, Modifier.weight(1f), helper = "wider stops are not day trades")
                NumberField("Min stop distance %", cfg.minStopPct, { vm.update { c -> c.copy(minStopPct = it) } }, Modifier.weight(1f), helper = "tighter stops sit inside noise", decimals = 2)
            }
        }

        SectionLabel("Exit rules")
        Tile(Modifier.padding(horizontal = Space.lg)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                NumberField("Target R", cfg.targetR, { vm.update { c -> c.copy(targetR = it) } }, Modifier.weight(1f), helper = "reward as a multiple of risk")
                NumberField("Breakeven at R", cfg.breakevenAtR, { vm.update { c -> c.copy(breakevenAtR = it) } }, Modifier.weight(1f), helper = "stop moves to entry")
            }
            Spacer(Modifier.height(Space.md))
            Text("Trail", style = TapeType.label01, color = Carbon.textHelper)
            Spacer(Modifier.height(6.dp))
            Segmented(TrailStyle.values().map { it to it.label }, cfg.trailStyle, { vm.update { c -> c.copy(trailStyle = it) } })
            Spacer(Modifier.height(4.dp))
            Text(cfg.trailStyle.description, style = TapeType.helper01, color = Carbon.textHelper)
            if (cfg.trailStyle == TrailStyle.ATR) {
                Spacer(Modifier.height(Space.md))
                NumberField("Trail ATR multiple", cfg.trailAtrMult, { vm.update { c -> c.copy(trailAtrMult = it) } }, helper = "stop = highest close − this × 5-minute ATR")
            }
        }
        ToggleRow("Half off at +1R", cfg.partialAtR != null, { vm.update { c -> c.copy(partialAtR = if (it) 1.0 else null) } }, helper = "Sell half at one R, stop to breakeven, trail the rest")
        ToggleRow("Exit on a 5-minute close under VWAP", cfg.exitOnVwapLoss, { vm.update { c -> c.copy(exitOnVwapLoss = it) } }, helper = "The thesis of every long here is holding VWAP")

        SectionLabel("Live desk")
        ToggleRow("Live desk", prefs.liveDesk, { vm.updatePrefs { p -> p.copy(liveDesk = it) } }, helper = "Background polling 8:00–16:10 ET with a persistent notification")
        Tile(Modifier.padding(horizontal = Space.lg)) {
            NumberField("Poll every (seconds)", prefs.pollSeconds.toDouble(), { vm.updatePrefs { p -> p.copy(pollSeconds = it.toInt()) } }, helper = "15–120. Yahoo throttles bursts; 30s suits a desk of 10 names", decimals = 0)
        }
        ToggleRow("Notify when a plan arms", prefs.notifyArmed, { vm.updatePrefs { p -> p.copy(notifyArmed = it) } }, helper = "So the buy-stop can be placed before the trigger")
        ToggleRow("Notify on entries", prefs.notifyEntries, { vm.updatePrefs { p -> p.copy(notifyEntries = it) } })
        ToggleRow("Notify on exits and partials", prefs.notifyExits, { vm.updatePrefs { p -> p.copy(notifyExits = it) } })
        ToggleRow("Notify when the stop moves", prefs.notifyStopMoves, { vm.updatePrefs { p -> p.copy(notifyStopMoves = it) } })
        ToggleRow("Keep the screen on", prefs.keepScreenOn, { vm.updatePrefs { p -> p.copy(keepScreenOn = it) } }, helper = "While Tape is in front")

        SectionLabel("Method")
        Tile(Modifier.padding(horizontal = Space.lg)) {
            Text("Data", style = TapeType.heading01, color = Carbon.textPrimary)
            Spacer(Modifier.height(Space.xs))
            Text(
                "Yahoo Finance public chart data: 1-minute prints for today, 5-minute bars for 60 sessions, daily bars for levels. US listings on Yahoo are real-time from Nasdaq and NYSE; the poll interval is the only lag, and every figure is stamped with the time of the print it came from.",
                style = TapeType.body01, color = Carbon.textSecondary
            )
            Spacer(Modifier.height(Space.md))
            Text("Decisions", style = TapeType.heading01, color = Carbon.textPrimary)
            Spacer(Modifier.height(Space.xs))
            Text(
                "Plans arm on completed 5-minute bars. Fills are read inside every bar against its high and low, the way resting buy-stop and stop-loss orders fill. The replay on each symbol page runs the very same code over the last 60 sessions, so a hit rate there is the hit rate of this rule set, not a marketing number.",
                style = TapeType.body01, color = Carbon.textSecondary
            )
            Spacer(Modifier.height(Space.md))
            Text("Replay assumptions", style = TapeType.heading01, color = Carbon.textPrimary)
            Spacer(Modifier.height(Space.xs))
            Text(BacktestResult.METHOD, style = TapeType.body01, color = Carbon.textSecondary)
            Spacer(Modifier.height(Space.md))
            Text("Long only. Not modeled: holidays, early closes, halts, slippage, commissions, borrow. Nothing here is advice; the desk measures and you decide.", style = TapeType.helper01, color = Carbon.textHelper)
            Spacer(Modifier.height(Space.md))
            Text("Tape ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = TapeType.code01, color = Carbon.textHelper)
        }
        Spacer(Modifier.height(Space.xxl))
    }
}

/** A numeric field that keeps its own text while typing and commits parsed values. */
@Composable
fun NumberField(
    label: String,
    value: Double,
    onCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
    helper: String? = null,
    decimals: Int = 1
) {
    val shown = remember(value, decimals) { if (decimals == 0) value.toLong().toString() else String.format(java.util.Locale.US, "%.${decimals}f", value).trimEnd('0').trimEnd('.') }
    var text by remember(shown) { mutableStateOf(shown) }
    val parsed = text.toDoubleOrNull()
    Field(
        label, text,
        onChange = { t ->
            text = t
            t.toDoubleOrNull()?.let { v -> if (v != value) onCommit(v) }
        },
        modifier = modifier, helper = helper, numeric = true,
        error = if (parsed == null && text.isNotBlank()) "Not a number" else null
    )
}

@Composable
private fun TimeField(label: String, value: LocalTime, onCommit: (LocalTime) -> Unit, modifier: Modifier = Modifier) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    val parsed = runCatching { LocalTime.parse(text) }.getOrNull()
    Field(
        label, text,
        onChange = { t -> text = t; runCatching { LocalTime.parse(t) }.getOrNull()?.let { if (it != value) onCommit(it) } },
        modifier = modifier, helper = "ET, 24-hour", error = if (parsed == null) "Use HH:MM" else null
    )
}

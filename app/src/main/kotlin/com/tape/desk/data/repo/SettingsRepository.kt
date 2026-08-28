package com.tape.desk.data.repo

import com.tape.desk.data.db.CacheDao
import com.tape.desk.data.db.CacheEntity
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.SetupKind
import com.tape.desk.engine.TrailStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime

/** Everything the user can set, persisted as JSON in the cache table. */
data class Prefs(
    val liveDesk: Boolean = false,
    val notifyArmed: Boolean = true,
    val notifyEntries: Boolean = true,
    val notifyExits: Boolean = true,
    val notifyStopMoves: Boolean = true,
    val pollSeconds: Int = 30,
    val keepScreenOn: Boolean = true
)

class SettingsRepository(private val cache: CacheDao) {
    companion object {
        private const val KEY_CONFIG = "config:desk"
        private const val KEY_PREFS = "config:prefs"
    }

    private val _config = MutableStateFlow(DeskConfig())
    val config: StateFlow<DeskConfig> = _config

    private val _prefs = MutableStateFlow(Prefs())
    val prefs: StateFlow<Prefs> = _prefs

    suspend fun load() {
        cache.get(KEY_CONFIG)?.let { runCatching { configFromJson(it.json) }.getOrNull() }?.let { _config.value = it }
        cache.get(KEY_PREFS)?.let { runCatching { prefsFromJson(it.json) }.getOrNull() }?.let { _prefs.value = it }
    }

    suspend fun saveConfig(c: DeskConfig) {
        val v = c.validated()
        _config.value = v
        cache.put(CacheEntity(KEY_CONFIG, configToJson(v).toString(), System.currentTimeMillis()))
    }

    suspend fun savePrefs(p: Prefs) {
        val v = p.copy(pollSeconds = p.pollSeconds.coerceIn(15, 120))
        _prefs.value = v
        cache.put(CacheEntity(KEY_PREFS, prefsToJson(v).toString(), System.currentTimeMillis()))
    }

    /** A short stable fingerprint of the rules, used to key cached backtests. */
    fun configHash(c: DeskConfig = _config.value): String =
        Integer.toHexString(configToJson(c.copy(accountSize = 0.0)).toString().hashCode())

    private fun configToJson(c: DeskConfig): JSONObject = ConfigJson.configToJson(c)
    private fun configFromJson(s: String): DeskConfig = ConfigJson.configFromJson(s)
    private fun prefsToJson(p: Prefs): JSONObject = ConfigJson.prefsToJson(p)
    private fun prefsFromJson(s: String): Prefs = ConfigJson.prefsFromJson(s)
}

/** DeskConfig and Prefs as JSON; kept pure so the round trip is testable. */
object ConfigJson {
    fun configToJson(c: DeskConfig): JSONObject = JSONObject().apply {
        put("accountSize", c.accountSize)
        put("riskPerTradePct", c.riskPerTradePct)
        put("maxPositionPct", c.maxPositionPct)
        put("maxTradesPerDay", c.maxTradesPerDay)
        put("dailyLossLimitR", c.dailyLossLimitR)
        put("targetR", c.targetR)
        put("minRewardRisk", c.minRewardRisk)
        put("openingRangeMinutes", c.openingRangeMinutes)
        put("minRelVolume", c.minRelVolume)
        put("minGapPct", c.minGapPct)
        put("maxStopPct", c.maxStopPct)
        put("minStopPct", c.minStopPct)
        put("breakevenAtR", c.breakevenAtR)
        put("trailStyle", c.trailStyle.name)
        put("trailAtrMult", c.trailAtrMult)
        put("partialAtR", c.partialAtR ?: JSONObject.NULL)
        put("exitOnVwapLoss", c.exitOnVwapLoss)
        put("avoidLunch", c.avoidLunch)
        put("noEntriesAfter", c.noEntriesAfter.toString())
        put("flatBy", c.flatBy.toString())
        put("enabledSetups", JSONArray(c.enabledSetups.map { it.name }.sorted()))
        put("requireMarketRiskOn", c.requireMarketRiskOn)
    }

    fun configFromJson(s: String): DeskConfig {
        val o = JSONObject(s)
        val d = DeskConfig()
        val setups = o.optJSONArray("enabledSetups")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> runCatching { SetupKind.valueOf(arr.getString(i)) }.getOrNull() }.toSet()
        } ?: d.enabledSetups
        return DeskConfig(
            accountSize = o.optDouble("accountSize", d.accountSize),
            riskPerTradePct = o.optDouble("riskPerTradePct", d.riskPerTradePct),
            maxPositionPct = o.optDouble("maxPositionPct", d.maxPositionPct),
            maxTradesPerDay = o.optInt("maxTradesPerDay", d.maxTradesPerDay),
            dailyLossLimitR = o.optDouble("dailyLossLimitR", d.dailyLossLimitR),
            targetR = o.optDouble("targetR", d.targetR),
            minRewardRisk = o.optDouble("minRewardRisk", d.minRewardRisk),
            openingRangeMinutes = o.optInt("openingRangeMinutes", d.openingRangeMinutes),
            minRelVolume = o.optDouble("minRelVolume", d.minRelVolume),
            minGapPct = o.optDouble("minGapPct", d.minGapPct),
            maxStopPct = o.optDouble("maxStopPct", d.maxStopPct),
            minStopPct = o.optDouble("minStopPct", d.minStopPct),
            breakevenAtR = o.optDouble("breakevenAtR", d.breakevenAtR),
            trailStyle = runCatching { TrailStyle.valueOf(o.optString("trailStyle", d.trailStyle.name)) }.getOrDefault(d.trailStyle),
            trailAtrMult = o.optDouble("trailAtrMult", d.trailAtrMult),
            partialAtR = if (o.isNull("partialAtR")) null else o.optDouble("partialAtR"),
            exitOnVwapLoss = o.optBoolean("exitOnVwapLoss", d.exitOnVwapLoss),
            avoidLunch = o.optBoolean("avoidLunch", d.avoidLunch),
            noEntriesAfter = runCatching { LocalTime.parse(o.optString("noEntriesAfter")) }.getOrDefault(d.noEntriesAfter),
            flatBy = runCatching { LocalTime.parse(o.optString("flatBy")) }.getOrDefault(d.flatBy),
            enabledSetups = setups,
            requireMarketRiskOn = o.optBoolean("requireMarketRiskOn", d.requireMarketRiskOn)
        ).validated()
    }

    fun prefsToJson(p: Prefs): JSONObject = JSONObject().apply {
        put("liveDesk", p.liveDesk)
        put("notifyArmed", p.notifyArmed)
        put("notifyEntries", p.notifyEntries)
        put("notifyExits", p.notifyExits)
        put("notifyStopMoves", p.notifyStopMoves)
        put("pollSeconds", p.pollSeconds)
        put("keepScreenOn", p.keepScreenOn)
    }

    fun prefsFromJson(s: String): Prefs {
        val o = JSONObject(s)
        val d = Prefs()
        return Prefs(
            liveDesk = o.optBoolean("liveDesk", d.liveDesk),
            notifyArmed = o.optBoolean("notifyArmed", d.notifyArmed),
            notifyEntries = o.optBoolean("notifyEntries", d.notifyEntries),
            notifyExits = o.optBoolean("notifyExits", d.notifyExits),
            notifyStopMoves = o.optBoolean("notifyStopMoves", d.notifyStopMoves),
            pollSeconds = o.optInt("pollSeconds", d.pollSeconds),
            keepScreenOn = o.optBoolean("keepScreenOn", d.keepScreenOn)
        )
    }
}

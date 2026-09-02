package com.tape.desk.data.repo

import com.tape.desk.engine.BacktestResult
import com.tape.desk.engine.Backtester
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.Sessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Runs the replay on demand; results are memoized per symbol and rule set. */
class BacktestRepository(
    private val market: MarketRepository,
    private val settings: SettingsRepository
) {
    private data class Key(val symbol: String, val hash: String)
    private val memo = ConcurrentHashMap<Key, BacktestResult>()

    /** The memoized replay for this symbol and rule set, if one has run this hour; never runs it. */
    fun cached(symbol: String, config: DeskConfig = settings.config.value): BacktestResult? {
        val cached = memo[Key(symbol, settings.configHash(config))] ?: return null
        return cached.takeIf { Sessions.nowTs() - it.computedAt < 3600L }
    }

    suspend fun run(symbol: String, config: DeskConfig = settings.config.value, force: Boolean = false): Feed<BacktestResult?> {
        val key = Key(symbol, settings.configHash(config))
        if (!force) memo[key]?.let { cached ->
            // Reuse for an hour; a new session's bars change the answer.
            if (Sessions.nowTs() - cached.computedAt < 3600L) return Feed(cached, FeedStatus.CACHED, cached.computedAt)
        }
        val hist = market.history5m(symbol, force = force)
        if (hist.data.isEmpty()) return Feed(null, FeedStatus.FAILED, 0L)
        val daily = market.daily(symbol)
        val result = withContext(Dispatchers.Default) {
            Backtester.run(symbol, hist.data, daily.data, config, Sessions.nowTs())
        }
        memo[key] = result
        return Feed(result, if (hist.status == FeedStatus.LIVE) FeedStatus.LIVE else hist.status, result.computedAt)
    }
}

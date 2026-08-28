package com.tape.desk.data.repo

import com.tape.desk.data.remote.ScreenerRow
import com.tape.desk.engine.Phase
import com.tape.desk.engine.Sessions
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One gapping name, every figure measured from Yahoo's own fields or today's bars. */
data class Gapper(
    val symbol: String,
    val name: String,
    val reference: Double,          // pre-market price before the open, the open after
    val previousClose: Double,      // the last regular close the gap is measured from
    val gapPct: Double,
    val lastPrice: Double?,         // during the session: the latest print
    val avgVolume3m: Long?,
    val marketCap: Double?,
    val exchange: String,
    val delayedByMinutes: Int,
    val preHigh: Double?,
    val preLow: Double?,
    val preBars: Int
)

data class ScanResult(
    val rows: List<Gapper>,
    val fetchedAt: Long,
    val phase: Phase,
    val preMarketRead: Boolean,
    val sources: List<String>,
    val minGapPct: Double,
    val error: String?
)

/**
 * The gap arithmetic, pure so it is testable against recorded screens.
 *
 * Yahoo's "previous close" moves with the session it considers current:
 * before the open, `regularMarketPrice` is still yesterday's close and
 * `regularMarketPreviousClose` is the day before that. So the pre-market
 * gap is `preMarketChangePercent` against `regularMarketPrice`, and only
 * once the session is open is it the open against `regularMarketPreviousClose`.
 */
object GapMath {
    const val MIN_PRICE = 2.0
    const val MAX_PRICE = 1_000.0
    const val MIN_AVG_VOLUME = 300_000L

    fun beforeOpen(now: Long): Boolean {
        val today = Sessions.dateOf(now)
        return now < Sessions.regularStart(today) && !Sessions.isWeekend(today)
    }

    /** Null when the row cannot be read honestly for this moment. */
    fun candidate(r: ScreenerRow, now: Long): Gapper? {
        if (r.price < MIN_PRICE || r.price > MAX_PRICE) return null
        if ((r.avgVolume3m ?: 0L) < MIN_AVG_VOLUME) return null
        val today = Sessions.dateOf(now)
        val regStart = Sessions.regularStart(today)
        val preStart = Sessions.preStart(today)
        return if (beforeOpen(now)) {
            // The pre-market print must come from today's pre-market session.
            val pm = r.preMarketPrice ?: return null
            val pmTs = r.preMarketTs ?: return null
            if (pmTs < preStart) return null
            val lastClose = r.price
            val gap = r.preMarketChangePct ?: ((pm / lastClose - 1.0) * 100.0)
            Gapper(r.symbol, r.name, pm, lastClose, gap, null, r.avgVolume3m, r.marketCap, r.exchange, r.delayedByMinutes, null, null, 0)
        } else {
            // Session open (or over): the regular print must be from today.
            val rTs = r.regularMarketTs ?: return null
            if (rTs < regStart) return null
            val open = r.open ?: return null
            val gap = (open / r.previousClose - 1.0) * 100.0
            Gapper(r.symbol, r.name, open, r.previousClose, gap, r.price, r.avgVolume3m, r.marketCap, r.exchange, r.delayedByMinutes, null, null, 0)
        }
    }

    fun candidates(rows: Collection<ScreenerRow>, now: Long, minGapPct: Double): List<Gapper> =
        rows.mapNotNull { candidate(it, now) }.filter { it.gapPct >= minGapPct }.sortedByDescending { it.gapPct }
}

/**
 * Gappers from Yahoo's predefined screens, ranked by gap, the top names
 * enriched with their own pre-market range. Runs on demand.
 */
class ScanRepository(private val market: MarketRepository, private val yahoo: com.tape.desk.data.remote.YahooClient) {
    companion object {
        val SOURCES = listOf("day_gainers", "most_actives", "small_cap_gainers", "aggressive_small_caps")
        private const val ENRICH_TOP = 15
    }

    private val _last = MutableStateFlow<ScanResult?>(null)
    val last: StateFlow<ScanResult?> = _last
    private val lock = Mutex()

    suspend fun scan(minGapPct: Double): ScanResult = lock.withLock {
        val now = Sessions.nowTs()
        val today = Sessions.dateOf(now)
        val regStart = Sessions.regularStart(today)
        val preStart = Sessions.preStart(today)
        val pool = LinkedHashMap<String, ScreenerRow>()
        var failures = 0
        coroutineScope {
            SOURCES.map { id -> async { runCatching { yahoo.screener(id) }.getOrDefault(emptyList()) } }.awaitAll()
        }.forEach { list -> if (list.isEmpty()) failures++ else list.forEach { pool.putIfAbsent(it.symbol, it) } }

        val candidates = GapMath.candidates(pool.values, now, minGapPct)

        val enriched = coroutineScope {
            candidates.take(ENRICH_TOP).map { g ->
                async {
                    val chart = market.today(g.symbol).data ?: return@async g
                    val pre = chart.bars.filter { it.ts >= preStart && it.ts < regStart }
                    if (pre.isEmpty()) g else g.copy(preHigh = pre.maxOf { it.high }, preLow = pre.minOf { it.low }, preBars = pre.size)
                }
            }.awaitAll()
        } + candidates.drop(ENRICH_TOP)

        val result = ScanResult(
            rows = enriched,
            fetchedAt = now,
            phase = Sessions.phase(now),
            preMarketRead = GapMath.beforeOpen(now),
            sources = SOURCES,
            minGapPct = minGapPct,
            error = when {
                pool.isEmpty() -> "Yahoo screens returned nothing — try again in a minute"
                failures > 0 -> "$failures of ${SOURCES.size} screens did not answer"
                else -> null
            }
        )
        _last.value = result
        result
    }
}

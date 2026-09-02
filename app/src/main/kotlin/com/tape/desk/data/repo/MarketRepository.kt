package com.tape.desk.data.repo

import com.tape.desk.data.db.CacheDao
import com.tape.desk.data.db.CacheEntity
import com.tape.desk.data.remote.Chart
import com.tape.desk.data.remote.ChartMeta
import com.tape.desk.data.remote.Headline
import com.tape.desk.data.remote.YahooClient
import com.tape.desk.engine.Bar
import com.tape.desk.engine.Sessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** How fresh a read is — shown next to every number that came from it. */
enum class FeedStatus { LIVE, CACHED, STALE, FAILED }

data class Feed<T>(val data: T, val status: FeedStatus, val fetchedAt: Long) {
    val isUsable: Boolean get() = status != FeedStatus.FAILED
}

/**
 * Bars and headlines with honest caching. Today's 1-minute prints are never
 * served older than the poll interval; history is refreshed once per session.
 */
class MarketRepository(
    private val yahoo: YahooClient,
    private val cache: CacheDao
) {
    companion object {
        private const val HISTORY_MAX_AGE_S = 4 * 3600L
        private const val DAILY_MAX_AGE_S = 4 * 3600L
        private const val NEWS_MAX_AGE_S = 10 * 60L
    }

    private val locks = HashMap<String, Mutex>()
    private fun lockFor(key: String): Mutex = synchronized(locks) { locks.getOrPut(key) { Mutex() } }

    /** Parsed bars per cache key, valid while the Room row's timestamp is unchanged — a poll must not re-parse 60 days of bars. */
    private val memo = HashMap<String, Pair<Long, List<Bar>>>()
    private fun memoGet(key: String, updatedAt: Long): List<Bar>? = synchronized(memo) { memo[key]?.takeIf { it.first == updatedAt }?.second }
    private fun memoPut(key: String, updatedAt: Long, bars: List<Bar>) = synchronized(memo) { memo[key] = updatedAt to bars }

    /** Today's 1-minute bars including pre/post prints, plus the quote meta. Always a network read. */
    suspend fun today(symbol: String): Feed<Chart?> {
        val c = yahoo.chart(symbol, range = "1d", interval = "1m", includePrePost = true)
        if (c != null) {
            cache.put(CacheEntity("today:$symbol", chartToJson(c).toString(), System.currentTimeMillis()))
            return Feed(c, FeedStatus.LIVE, c.fetchedAt)
        }
        val cached = cache.get("today:$symbol") ?: return Feed(null, FeedStatus.FAILED, 0L)
        val parsed = chartFromJson(cached.json) ?: return Feed(null, FeedStatus.FAILED, 0L)
        return Feed(parsed, FeedStatus.STALE, cached.updatedAt / 1000L)
    }

    /** Sixty days of 5-minute bars with pre/post prints, refreshed a few times a day. */
    suspend fun history5m(symbol: String, force: Boolean = false): Feed<List<Bar>> =
        cachedBars("bars5m:$symbol", HISTORY_MAX_AGE_S, force) {
            yahoo.chart(symbol, range = "60d", interval = "5m", includePrePost = true)?.bars
        }

    /** Six months of daily bars: yesterday's official levels, average volume, daily ATR, and the 30-session backdrop with its averages warmed up. */
    suspend fun daily(symbol: String, force: Boolean = false): Feed<List<Bar>> =
        cachedBars("daily:$symbol", DAILY_MAX_AGE_S, force) {
            yahoo.chart(symbol, range = "6mo", interval = "1d", includePrePost = false)?.bars
        }

    suspend fun quoteMeta(symbol: String): ChartMeta? =
        yahoo.chart(symbol, range = "1d", interval = "5m", includePrePost = false)?.meta

    suspend fun news(symbol: String, force: Boolean = false): Feed<List<Headline>> {
        val key = "news:$symbol"
        val now = System.currentTimeMillis()
        val cached = cache.get(key)
        if (!force && cached != null && now - cached.updatedAt <= NEWS_MAX_AGE_S * 1000L) {
            return Feed(newsFromJson(cached.json), FeedStatus.CACHED, cached.updatedAt / 1000L)
        }
        val fresh = yahoo.news(symbol)
        if (fresh.isNotEmpty()) {
            cache.put(CacheEntity(key, newsToJson(fresh).toString(), now))
            return Feed(fresh, FeedStatus.LIVE, now / 1000L)
        }
        return if (cached != null) Feed(newsFromJson(cached.json), FeedStatus.STALE, cached.updatedAt / 1000L)
        else Feed(emptyList(), FeedStatus.FAILED, 0L)
    }

    suspend fun search(query: String): List<Pair<String, String>> = yahoo.search(query)

    val lastRateLimitTs: Long get() = yahoo.lastRateLimitTs

    private suspend fun cachedBars(
        key: String, maxAgeS: Long, force: Boolean, fetch: suspend () -> List<Bar>?
    ): Feed<List<Bar>> = lockFor(key).withLock {
        val now = System.currentTimeMillis()
        val cached = cache.get(key)
        fun parsed(row: CacheEntity): List<Bar> =
            memoGet(key, row.updatedAt) ?: barsFromJson(row.json).also { memoPut(key, row.updatedAt, it) }
        if (!force && cached != null && now - cached.updatedAt <= maxAgeS * 1000L) {
            val bars = parsed(cached)
            if (bars.isNotEmpty()) return@withLock Feed(bars, FeedStatus.CACHED, cached.updatedAt / 1000L)
        }
        val fresh = fetch()
        if (!fresh.isNullOrEmpty()) {
            cache.put(CacheEntity(key, barsToJson(fresh).toString(), now))
            memoPut(key, now, fresh)
            return@withLock Feed(fresh, FeedStatus.LIVE, now / 1000L)
        }
        if (cached != null) {
            val bars = parsed(cached)
            if (bars.isNotEmpty()) return@withLock Feed(bars, FeedStatus.STALE, cached.updatedAt / 1000L)
        }
        Feed(emptyList(), FeedStatus.FAILED, 0L)
    }

    suspend fun purgeOld() = withContext(Dispatchers.IO) {
        cache.purgeOlderThan(System.currentTimeMillis() - 14L * 86_400_000L)
    }

    // ---- JSON --------------------------------------------------------------

    private fun barsToJson(bars: List<Bar>): JSONArray = JSONArray().apply {
        for (b in bars) put(JSONArray().put(b.ts).put(b.open).put(b.high).put(b.low).put(b.close).put(b.volume))
    }

    private fun barsFromJson(s: String): List<Bar> = try {
        val arr = JSONArray(s)
        val out = ArrayList<Bar>(arr.length())
        for (i in 0 until arr.length()) {
            val a = arr.optJSONArray(i) ?: continue
            val b = Bar(a.getLong(0), a.getDouble(1), a.getDouble(2), a.getDouble(3), a.getDouble(4), a.getLong(5))
            if (b.isValid) out.add(b)
        }
        out
    } catch (_: Exception) {
        emptyList()
    }

    private fun chartToJson(c: Chart): JSONObject = JSONObject().apply {
        put("symbol", c.meta.symbol); put("currency", c.meta.currency); put("exchange", c.meta.exchange)
        put("timezone", c.meta.timezone); put("price", c.meta.price); put("previousClose", c.meta.previousClose)
        put("priceTs", c.meta.priceTs); put("dayHigh", c.meta.dayHigh ?: JSONObject.NULL)
        put("dayLow", c.meta.dayLow ?: JSONObject.NULL); put("dayVolume", c.meta.dayVolume ?: JSONObject.NULL)
        c.meta.periods?.let {
            put("preStart", it.preStart); put("regularStart", it.regularStart)
            put("regularEnd", it.regularEnd); put("postEnd", it.postEnd)
        }
        put("fetchedAt", c.fetchedAt)
        put("bars", barsToJson(c.bars))
    }

    private fun chartFromJson(s: String): Chart? = try {
        val o = JSONObject(s)
        val periods = if (o.has("regularStart"))
            com.tape.desk.data.remote.TradingPeriods(o.getLong("preStart"), o.getLong("regularStart"), o.getLong("regularEnd"), o.getLong("postEnd"))
        else null
        Chart(
            ChartMeta(
                symbol = o.getString("symbol"), currency = o.optString("currency", "USD"),
                exchange = o.optString("exchange", ""), timezone = o.optString("timezone", ""),
                price = o.getDouble("price"), previousClose = o.optDouble("previousClose", 0.0),
                priceTs = o.optLong("priceTs", 0L),
                dayHigh = if (o.isNull("dayHigh")) null else o.optDouble("dayHigh"),
                dayLow = if (o.isNull("dayLow")) null else o.optDouble("dayLow"),
                dayVolume = if (o.isNull("dayVolume")) null else o.optLong("dayVolume"),
                periods = periods
            ),
            barsFromJson(o.getJSONArray("bars").toString()),
            o.optLong("fetchedAt", 0L)
        )
    } catch (_: Exception) {
        null
    }

    private fun newsToJson(list: List<Headline>): JSONArray = JSONArray().apply {
        for (h in list) put(JSONObject().apply {
            put("title", h.title); put("publisher", h.publisher); put("ts", h.publishedTs); put("url", h.url)
        })
    }

    private fun newsFromJson(s: String): List<Headline> = try {
        val arr = JSONArray(s)
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Headline(it.optString("title"), it.optString("publisher"), it.optLong("ts"), it.optString("url")) }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

/** The last completed weekday's date in New York, for "is history current" checks. */
fun lastSessionDate(now: LocalDate = Sessions.todayNy()): LocalDate = Sessions.lastWeekday(now)

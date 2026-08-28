package com.tape.desk.data.remote

import com.tape.desk.engine.Bar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** The trading-period boundaries Yahoo reports with a chart — epoch seconds. */
data class TradingPeriods(val preStart: Long, val regularStart: Long, val regularEnd: Long, val postEnd: Long)

data class ChartMeta(
    val symbol: String,
    val currency: String,
    val exchange: String,
    val timezone: String,
    val price: Double,
    val previousClose: Double,
    val priceTs: Long,
    val dayHigh: Double?,
    val dayLow: Double?,
    val dayVolume: Long?,
    val periods: TradingPeriods?
)

data class Chart(val meta: ChartMeta, val bars: List<Bar>, val fetchedAt: Long)

data class ScreenerRow(
    val symbol: String,
    val name: String,
    val price: Double,
    val changePct: Double,
    val previousClose: Double,
    val open: Double?,
    val preMarketPrice: Double?,
    val preMarketChangePct: Double?,
    val preMarketTs: Long?,
    val regularMarketTs: Long?,
    val volume: Long?,
    val avgVolume10d: Long?,
    val avgVolume3m: Long?,
    val marketCap: Double?,
    val sharesOutstanding: Long?,
    val marketState: String,
    val exchange: String,
    val delayedByMinutes: Int
)

data class Headline(
    val title: String,
    val publisher: String,
    val publishedTs: Long,
    val url: String
)

/**
 * Yahoo Finance's public chart, screener, search and news endpoints. No key,
 * no crumb for these calls. Every method returns empty/null on failure —
 * callers decide how to say "no data", never how to fake it.
 */
class YahooClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .dispatcher(Dispatcher().apply { maxRequests = 6; maxRequestsPerHost = 6 })
        .build()
) {
    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
        private const val BASE = "https://query1.finance.yahoo.com"
    }

    @Volatile var lastRateLimitTs: Long = 0L
        private set

    /** v8 chart. [range] like "1d"/"60d"/"3mo", [interval] like "1m"/"5m"/"1d". */
    suspend fun chart(symbol: String, range: String, interval: String, includePrePost: Boolean): Chart? =
        withContext(Dispatchers.IO) {
            try {
                val url = "$BASE/v8/finance/chart".toHttpUrl().newBuilder()
                    .addPathSegment(symbol)
                    .addQueryParameter("range", range)
                    .addQueryParameter("interval", interval)
                    .addQueryParameter("includePrePost", includePrePost.toString())
                    .addQueryParameter("events", "div,splits")
                    .build().toString()
                val root = getJson(url) ?: return@withContext null
                parseChart(root, System.currentTimeMillis() / 1000L)
            } catch (_: Exception) {
                null
            }
        }

    /** Pure parse of a v8 chart body; exposed for tests against recorded responses. */
    fun parseChart(root: JSONObject, fetchedAt: Long): Chart? {
        val result = root.optJSONObject("chart")?.optJSONArray("result")?.optJSONObject(0) ?: return null
        val meta = parseMeta(result.optJSONObject("meta") ?: return null) ?: return null
        return Chart(meta, parseBars(result), fetchedAt)
    }

    private fun parseMeta(m: JSONObject): ChartMeta? {
        val symbol = m.optString("symbol", "")
        val price = m.optDouble("regularMarketPrice", Double.NaN)
        if (symbol.isEmpty() || price.isNaN()) return null
        val prev = m.optDouble("chartPreviousClose", m.optDouble("previousClose", Double.NaN))
        val ctp = m.optJSONObject("currentTradingPeriod")
        val periods = if (ctp != null) {
            val pre = ctp.optJSONObject("pre"); val reg = ctp.optJSONObject("regular"); val post = ctp.optJSONObject("post")
            if (pre != null && reg != null && post != null)
                TradingPeriods(pre.optLong("start"), reg.optLong("start"), reg.optLong("end"), post.optLong("end"))
            else null
        } else null
        return ChartMeta(
            symbol = symbol,
            currency = m.optString("currency", "USD"),
            exchange = m.optString("exchangeName", ""),
            timezone = m.optString("exchangeTimezoneName", ""),
            price = price,
            previousClose = if (prev.isNaN()) 0.0 else prev,
            priceTs = m.optLong("regularMarketTime", 0L),
            dayHigh = m.optDouble("regularMarketDayHigh", Double.NaN).takeUnless { it.isNaN() },
            dayLow = m.optDouble("regularMarketDayLow", Double.NaN).takeUnless { it.isNaN() },
            dayVolume = if (m.has("regularMarketVolume")) m.optLong("regularMarketVolume") else null,
            periods = periods
        )
    }

    private fun parseBars(result: JSONObject): List<Bar> {
        val ts = result.optJSONArray("timestamp") ?: return emptyList()
        val q = result.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0) ?: return emptyList()
        val o = q.optJSONArray("open"); val h = q.optJSONArray("high"); val l = q.optJSONArray("low")
        val c = q.optJSONArray("close"); val v = q.optJSONArray("volume")
        if (o == null || h == null || l == null || c == null || v == null) return emptyList()
        val out = ArrayList<Bar>(ts.length())
        var lastTs = Long.MIN_VALUE
        for (i in 0 until ts.length()) {
            val t = ts.optLong(i, -1L)
            if (t <= lastTs) continue
            val bar = Bar(
                t,
                o.optDouble(i, Double.NaN), h.optDouble(i, Double.NaN),
                l.optDouble(i, Double.NaN), c.optDouble(i, Double.NaN),
                v.optLong(i, 0L)
            )
            if (!bar.isValid) continue
            out.add(bar)
            lastTs = t
        }
        return out
    }

    /** Predefined screener, US equities in USD only. */
    suspend fun screener(scrId: String, count: Int = 100): List<ScreenerRow> = withContext(Dispatchers.IO) {
        try {
            val url = "$BASE/v1/finance/screener/predefined/saved".toHttpUrl().newBuilder()
                .addQueryParameter("scrIds", scrId)
                .addQueryParameter("count", count.toString())
                .build().toString()
            val root = getJson(url) ?: return@withContext emptyList()
            parseScreener(root)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseScreener(root: JSONObject): List<ScreenerRow> {
        try {
            val quotes = root.optJSONObject("finance")?.optJSONArray("result")?.optJSONObject(0)?.optJSONArray("quotes")
                ?: return emptyList()
            val out = ArrayList<ScreenerRow>(quotes.length())
            for (i in 0 until quotes.length()) {
                val q = quotes.optJSONObject(i) ?: continue
                if (!q.optString("quoteType").equals("EQUITY", true)) continue
                if (!q.optString("currency", "USD").equals("USD", true)) continue
                if (!q.optString("market", "us_market").equals("us_market", true)) continue
                val symbol = q.optString("symbol", "")
                val price = q.optDouble("regularMarketPrice", Double.NaN)
                val prev = q.optDouble("regularMarketPreviousClose", Double.NaN)
                if (symbol.isEmpty() || price.isNaN() || price <= 0.0 || prev.isNaN() || prev <= 0.0) continue
                out.add(
                    ScreenerRow(
                        symbol = symbol,
                        name = q.optString("displayName", q.optString("shortName", q.optString("longName", ""))),
                        price = price,
                        changePct = q.optDouble("regularMarketChangePercent", 0.0).takeUnless { it.isNaN() } ?: 0.0,
                        previousClose = prev,
                        open = q.optDouble("regularMarketOpen", Double.NaN).takeUnless { it.isNaN() },
                        preMarketPrice = q.optDouble("preMarketPrice", Double.NaN).takeUnless { it.isNaN() },
                        preMarketChangePct = q.optDouble("preMarketChangePercent", Double.NaN).takeUnless { it.isNaN() },
                        preMarketTs = if (q.has("preMarketTime")) q.optLong("preMarketTime") else null,
                        regularMarketTs = if (q.has("regularMarketTime")) q.optLong("regularMarketTime") else null,
                        volume = if (q.has("regularMarketVolume")) q.optLong("regularMarketVolume") else null,
                        avgVolume10d = if (q.has("averageDailyVolume10Day")) q.optLong("averageDailyVolume10Day") else null,
                        avgVolume3m = if (q.has("averageDailyVolume3Month")) q.optLong("averageDailyVolume3Month") else null,
                        marketCap = q.optDouble("marketCap", Double.NaN).takeUnless { it.isNaN() },
                        sharesOutstanding = if (q.has("sharesOutstanding")) q.optLong("sharesOutstanding") else null,
                        marketState = q.optString("marketState", ""),
                        exchange = q.optString("fullExchangeName", q.optString("exchange", "")),
                        delayedByMinutes = q.optInt("exchangeDataDelayedBy", 0)
                    )
                )
            }
            return out
        } catch (_: Exception) {
            return emptyList()
        }
    }

    /** Recent headlines Yahoo attaches to a symbol search, newest first. */
    suspend fun news(symbol: String, count: Int = 8): List<Headline> = withContext(Dispatchers.IO) {
        try {
            val url = "$BASE/v1/finance/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", symbol)
                .addQueryParameter("quotesCount", "0")
                .addQueryParameter("newsCount", count.toString())
                .build().toString()
            val root = getJson(url) ?: return@withContext emptyList()
            parseNews(root)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseNews(root: JSONObject): List<Headline> {
        val arr = root.optJSONArray("news") ?: return emptyList()
        val out = ArrayList<Headline>(arr.length())
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i) ?: continue
            val title = n.optString("title", "").trim()
            if (title.isEmpty()) continue
            out.add(Headline(title, n.optString("publisher", ""), n.optLong("providerPublishTime", 0L), n.optString("link", "")))
        }
        return out.sortedByDescending { it.publishedTs }
    }

    /** Symbol lookup: (symbol, name) for US equities and ETFs. */
    suspend fun search(query: String): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        try {
            if (query.isBlank()) return@withContext emptyList()
            val url = "$BASE/v1/finance/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query.trim())
                .addQueryParameter("quotesCount", "10")
                .addQueryParameter("newsCount", "0")
                .build().toString()
            val root = getJson(url) ?: return@withContext emptyList()
            val quotes = root.optJSONArray("quotes") ?: return@withContext emptyList()
            val out = ArrayList<Pair<String, String>>()
            for (i in 0 until quotes.length()) {
                val q = quotes.optJSONObject(i) ?: continue
                val type = q.optString("quoteType", "")
                if (!type.equals("EQUITY", true) && !type.equals("ETF", true)) continue
                val exch = q.optString("exchange", "")
                if (exch !in setOf("NMS", "NYQ", "NGM", "NCM", "ASE", "PCX", "BTS", "NYS")) continue
                val symbol = q.optString("symbol", "")
                if (symbol.isEmpty() || symbol.contains('.')) continue
                out.add(symbol to q.optString("shortname", q.optString("longname", "")))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * One GET parsed as JSON. Yahoo answers 429 to bursts; that gets two
     * short backoffs, then reads as missing data (never as a fake value).
     */
    private fun getJson(url: String): JSONObject? {
        val waits = longArrayOf(0L, 800L, 2_000L)
        for (attempt in waits.indices) {
            if (waits[attempt] > 0L) Thread.sleep(waits[attempt])
            try {
                val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
                http.newCall(request).execute().use { response ->
                    if (response.code == 429) {
                        lastRateLimitTs = System.currentTimeMillis() / 1000L
                        return@use
                    }
                    if (!response.isSuccessful) return null
                    val body = response.body?.string() ?: return null
                    return JSONObject(body)
                }
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }
}

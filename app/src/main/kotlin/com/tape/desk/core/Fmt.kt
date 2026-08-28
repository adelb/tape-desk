package com.tape.desk.core

import com.tape.desk.engine.Sessions
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Every number the UI prints goes through here, so the desk reads one way. */
object Fmt {
    private val hm: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm", Locale.US)
    private val hms: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm:ss", Locale.US)
    private val dayShort: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)
    private val dayCompact: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.US)
    private val dateIso: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun price(x: Double?): String = when {
        x == null || x.isNaN() -> "—"
        abs(x) < 1.0 -> String.format(Locale.US, "%.3f", x)
        abs(x) >= 10_000.0 -> String.format(Locale.US, "%,.2f", x)
        else -> String.format(Locale.US, "%.2f", x)
    }

    fun money(x: Double?, decimals: Int = 0): String =
        if (x == null || x.isNaN()) "—"
        else if (x < 0) "−$" + String.format(Locale.US, "%,.${decimals}f", -x)
        else "$" + String.format(Locale.US, "%,.${decimals}f", x)

    fun signedMoney(x: Double?): String {
        if (x == null || x.isNaN()) return "—"
        val v = zeroed(x, 0)
        return (if (v >= 0) "+$" else "−$") + String.format(Locale.US, "%,.0f", abs(v))
    }

    fun pct(x: Double?, decimals: Int = 1): String =
        if (x == null || x.isNaN()) "—" else String.format(Locale.US, "%.${decimals}f%%", x)

    /** Values that would print as −0.0 are zero. */
    private fun zeroed(x: Double, decimals: Int): Double = if (abs(x) < 0.5 * Math.pow(10.0, -decimals.toDouble())) 0.0 else x

    fun signedPct(x: Double?, decimals: Int = 1): String {
        if (x == null || x.isNaN()) return "—"
        val v = zeroed(x, decimals)
        return when {
            v > 0 -> String.format(Locale.US, "+%.${decimals}f%%", v)
            v < 0 -> String.format(Locale.US, "−%.${decimals}f%%", -v)
            else -> String.format(Locale.US, "%.${decimals}f%%", 0.0)
        }
    }

    fun r(x: Double?, decimals: Int = 2): String {
        if (x == null || x.isNaN()) return "—"
        val v = zeroed(x, decimals)
        return when {
            v > 0 -> String.format(Locale.US, "+%.${decimals}fR", v)
            v < 0 -> String.format(Locale.US, "−%.${decimals}fR", -v)
            else -> String.format(Locale.US, "%.${decimals}fR", 0.0)
        }
    }

    fun ratio(x: Double?, decimals: Int = 1): String =
        if (x == null || x.isNaN()) "—" else String.format(Locale.US, "%.${decimals}f×", x)

    fun volume(v: Long?): String = when {
        v == null -> "—"
        v >= 1_000_000_000L -> String.format(Locale.US, "%.2fB", v / 1e9)
        v >= 1_000_000L -> String.format(Locale.US, "%.1fM", v / 1e6)
        v >= 1_000L -> String.format(Locale.US, "%.0fK", v / 1e3)
        else -> v.toString()
    }

    fun volume(v: Double?): String = volume(v?.toLong())

    fun shares(n: Int): String = String.format(Locale.US, "%,d", n)

    fun int(n: Int): String = String.format(Locale.US, "%,d", n)

    /** New York wall-clock time of an epoch-seconds instant, e.g. "9:47". */
    fun timeNy(ts: Long?): String =
        if (ts == null || ts <= 0L) "—" else Instant.ofEpochSecond(ts).atZone(Sessions.NY).format(hm)

    fun timeNySeconds(ts: Long?): String =
        if (ts == null || ts <= 0L) "—" else Instant.ofEpochSecond(ts).atZone(Sessions.NY).format(hms)

    fun dateShort(ts: Long?): String =
        if (ts == null || ts <= 0L) "—" else Instant.ofEpochSecond(ts).atZone(Sessions.NY).format(dayShort)

    fun dateCompact(d: java.time.LocalDate?): String = d?.format(dayCompact) ?: "—"
    fun date(d: java.time.LocalDate?): String = d?.format(dateIso) ?: "—"
    fun dateShort(d: java.time.LocalDate?): String = d?.format(dayShort) ?: "—"

    /** "12s", "3m", "2h" — how long ago an instant was. */
    fun age(ts: Long?, nowTs: Long = Sessions.nowTs()): String {
        if (ts == null || ts <= 0L) return "—"
        val s = (nowTs - ts).coerceAtLeast(0L)
        return when {
            s < 60 -> "${s}s"
            s < 3600 -> "${s / 60}m"
            s < 86_400 -> "${s / 3600}h"
            else -> "${s / 86_400}d"
        }
    }

    fun oneDecimal(x: Double?): String = if (x == null || x.isNaN()) "—" else String.format(Locale.US, "%.1f", x)
    fun twoDecimal(x: Double?): String = if (x == null || x.isNaN()) "—" else String.format(Locale.US, "%.2f", x)
}

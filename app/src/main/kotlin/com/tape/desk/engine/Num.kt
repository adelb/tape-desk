package com.tape.desk.engine

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Plain-number formatting for engine text. UI formatting lives in core/Fmt. */
object Num {
    fun price(x: Double): String = when {
        x.isNaN() -> "—"
        abs(x) < 1.0 -> String.format(Locale.US, "%.3f", x)
        else -> String.format(Locale.US, "%.2f", x)
    }

    fun pct(x: Double, decimals: Int = 1): String =
        if (x.isNaN()) "—" else String.format(Locale.US, "%.${decimals}f%%", x)

    /** Signed with a real minus sign, the same glyph the screens use. */
    private fun signed(x: Double, decimals: Int, suffix: String): String {
        if (x.isNaN()) return "—"
        val v = if (abs(x) < 0.5 * Math.pow(10.0, -decimals.toDouble())) 0.0 else x
        return when {
            v > 0 -> String.format(Locale.US, "+%.${decimals}f%s", v, suffix)
            v < 0 -> String.format(Locale.US, "−%.${decimals}f%s", -v, suffix)
            else -> String.format(Locale.US, "%.${decimals}f%s", 0.0, suffix)
        }
    }

    fun signedPct(x: Double, decimals: Int = 1): String = signed(x, decimals, "%")

    fun r(x: Double): String = signed(x, 2, "R")

    fun ratio(x: Double): String =
        if (x.isNaN()) "—" else String.format(Locale.US, "%.1f×", x)

    fun money(x: Double): String =
        if (x.isNaN()) "—" else String.format(Locale.US, "$%,.0f", x)

    fun volume(v: Long): String = when {
        v >= 1_000_000_000L -> String.format(Locale.US, "%.2fB", v / 1e9)
        v >= 1_000_000L -> String.format(Locale.US, "%.1fM", v / 1e6)
        v >= 1_000L -> String.format(Locale.US, "%.0fK", v / 1e3)
        else -> v.toString()
    }

    private val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm", Locale.US)

    /** New York wall-clock time of an instant, the way the screens print it ("9:47"). */
    fun time(ts: Long): String = Instant.ofEpochSecond(ts).atZone(Sessions.NY).format(clock)
}

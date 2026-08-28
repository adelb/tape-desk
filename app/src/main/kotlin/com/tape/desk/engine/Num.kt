package com.tape.desk.engine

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

    fun signedPct(x: Double, decimals: Int = 1): String =
        if (x.isNaN()) "—" else String.format(Locale.US, "%+.${decimals}f%%", x)

    fun r(x: Double): String =
        if (x.isNaN()) "—" else String.format(Locale.US, "%+.2fR", x)

    fun ratio(x: Double): String =
        if (x.isNaN()) "—" else String.format(Locale.US, "%.1f×", x)

    fun money(x: Double): String =
        if (x.isNaN()) "—" else String.format(Locale.US, "$%,.0f", x)
}

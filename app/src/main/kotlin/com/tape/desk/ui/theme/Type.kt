package com.tape.desk.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import com.tape.desk.R

val PlexSans = FontFamily(
    Font(R.font.plex_sans_regular, FontWeight.Normal),
    Font(R.font.plex_sans_medium, FontWeight.Medium),
    Font(R.font.plex_sans_semibold, FontWeight.SemiBold)
)

val PlexMono = FontFamily(
    Font(R.font.plex_mono_regular, FontWeight.Normal),
    Font(R.font.plex_mono_medium, FontWeight.Medium),
    Font(R.font.plex_mono_semibold, FontWeight.SemiBold)
)

private val tight = PlatformTextStyle(includeFontPadding = false)
private val trim = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun sans(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) = TextStyle(
    fontFamily = PlexSans, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
    letterSpacing = spacing.sp, platformStyle = tight, lineHeightStyle = trim
)

private fun mono(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) = TextStyle(
    fontFamily = PlexMono, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
    letterSpacing = spacing.sp, platformStyle = tight, lineHeightStyle = trim
)

/** Carbon's type scale, plus the mono numerals every figure on the desk uses. */
object TapeType {
    val label01 = sans(12, 16, FontWeight.Normal, 0.32f)
    val labelStrong = sans(12, 16, FontWeight.SemiBold, 0.32f)
    val helper01 = sans(12, 16, FontWeight.Normal, 0.32f)
    val bodyCompact01 = sans(14, 18, FontWeight.Normal, 0.16f)
    val body01 = sans(14, 20, FontWeight.Normal, 0.16f)
    val body02 = sans(16, 24)
    val headingCompact01 = sans(14, 18, FontWeight.SemiBold, 0.16f)
    val heading01 = sans(14, 20, FontWeight.SemiBold, 0.16f)
    val heading02 = sans(16, 24, FontWeight.SemiBold)
    val heading03 = sans(20, 28)
    val heading04 = sans(28, 36)
    val heading05 = sans(32, 40)

    val code01 = mono(12, 16, FontWeight.Normal, 0.32f)
    val code02 = mono(14, 20)
    val numSmall = mono(12, 16, FontWeight.Medium, 0.32f)
    val num = mono(14, 20, FontWeight.Medium)
    val numStrong = mono(14, 20, FontWeight.SemiBold)
    val numMedium = mono(16, 24, FontWeight.Medium)
    val numLarge = mono(28, 36, FontWeight.Medium)
    val numDisplay = mono(40, 48, FontWeight.Medium, -0.5f)
}

val TapeTypography = Typography(
    displayLarge = TapeType.heading05,
    displayMedium = TapeType.heading04,
    displaySmall = TapeType.heading03,
    headlineLarge = TapeType.heading04,
    headlineMedium = TapeType.heading03,
    headlineSmall = TapeType.heading02,
    titleLarge = TapeType.heading03,
    titleMedium = TapeType.heading02,
    titleSmall = TapeType.heading01,
    bodyLarge = TapeType.body02,
    bodyMedium = TapeType.body01,
    bodySmall = TapeType.helper01,
    labelLarge = TapeType.heading01,
    labelMedium = TapeType.labelStrong,
    labelSmall = TapeType.label01
)

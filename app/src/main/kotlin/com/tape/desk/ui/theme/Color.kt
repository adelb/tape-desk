package com.tape.desk.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * IBM Carbon, Gray 100 theme. One dark look, committed: the desk is a
 * terminal, and its ground never changes with the phone's theme.
 * Token names follow Carbon so the palette can be checked against the spec.
 */
object Carbon {
    // Ground and layers
    val background = Color(0xFF161616)
    val layer01 = Color(0xFF262626)
    val layer02 = Color(0xFF393939)
    val layer03 = Color(0xFF525252)
    val field01 = Color(0xFF262626)
    val field02 = Color(0xFF393939)

    // Borders
    val borderSubtle00 = Color(0xFF393939)
    val borderSubtle01 = Color(0xFF525252)
    val borderStrong = Color(0xFF6F6F6F)
    val borderInteractive = Color(0xFF4589FF)
    val focus = Color(0xFFFFFFFF)

    // Text
    val textPrimary = Color(0xFFF4F4F4)
    val textSecondary = Color(0xFFC6C6C6)
    val textHelper = Color(0xFF8D8D8D)
    val textPlaceholder = Color(0xFF6F6F6F)
    val textOnColor = Color(0xFFFFFFFF)
    val textInverse = Color(0xFF161616)
    val textDisabled = Color(0x40F4F4F4)

    // Interactive
    val link = Color(0xFF78A9FF)
    val interactive = Color(0xFF4589FF)
    val buttonPrimary = Color(0xFF0F62FE)
    val buttonPrimaryActive = Color(0xFF002D9C)
    val buttonSecondary = Color(0xFF6F6F6F)
    val buttonDanger = Color(0xFFDA1E28)
    val highlight = Color(0xFF001D6C)

    // Support
    val error = Color(0xFFFA4D56)
    val success = Color(0xFF42BE65)
    val warning = Color(0xFFF1C21B)
    val info = Color(0xFF4589FF)

    // Tags (background / foreground)
    val tagRedBg = Color(0xFFA2191F); val tagRedFg = Color(0xFFFFD7D9)
    val tagGreenBg = Color(0xFF044317); val tagGreenFg = Color(0xFF9EF0A5)
    val tagBlueBg = Color(0xFF0043CE); val tagBlueFg = Color(0xFFD0E2FF)
    val tagGrayBg = Color(0xFF525252); val tagGrayFg = Color(0xFFE0E0E0)
    val tagTealBg = Color(0xFF005D5D); val tagTealFg = Color(0xFF9EF0F0)
    val tagPurpleBg = Color(0xFF6929C4); val tagPurpleFg = Color(0xFFE8DAFF)
    val tagCyanBg = Color(0xFF00539A); val tagCyanFg = Color(0xFFBAE6FF)
    val tagMagentaBg = Color(0xFF9F1853); val tagMagentaFg = Color(0xFFFFD6E8)
    val tagWarmGrayBg = Color(0xFF565151); val tagWarmGrayFg = Color(0xFFE5E0DF)

    // Chart series (Carbon data-vis categorical, dark)
    val candleUp = success
    val candleDown = error
    val vwap = warning
    val vwapBand = Color(0x33F1C21B)
    val ema9 = Color(0xFF78A9FF)
    val ema20 = Color(0xFFBE95FF)
    val openingRange = Color(0x14FFFFFF)
    val levelPrev = Color(0xFF8D8D8D)
    val levelPre = Color(0xFF08BDBA)
    val entry = Color(0xFF4589FF)
    val stop = error
    val target = success
    val volume = Color(0x668D8D8D)
    val volumeUp = Color(0x6642BE65)
    val volumeDown = Color(0x66FA4D56)
    val volumeAvg = Color(0xFFC6C6C6)
    val crosshair = Color(0xFFC6C6C6)

    // History chart (Carbon data-vis, dark): the daily averages and the window's extremes
    val sma20 = Color(0xFFFF7EB6)
    val sma10 = Color(0xFF33B1FF)
    val levelWindow = Color(0xFF33B1FF)
    val daySeparator = Color(0xFF525252)
}

package com.tape.desk.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tape.desk.ui.theme.Carbon
import com.tape.desk.ui.theme.Space
import com.tape.desk.ui.theme.TapeType

/** Screen header: title on the ground, optional line under it, optional trailing content. */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = TapeType.heading03, color = Carbon.textPrimary)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = TapeType.helper01, color = Carbon.textHelper)
            }
        }
        if (trailing != null) trailing()
    }
}

/** A layer-01 tile: flat fill, square corners, no shadow. */
@Composable
fun Tile(
    modifier: Modifier = Modifier,
    padding: androidx.compose.ui.unit.Dp = Space.lg,
    bordered: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Carbon.layer01)
            .then(if (bordered) Modifier.border(1.dp, Carbon.borderSubtle01) else Modifier)
            .padding(padding),
        content = content
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: String? = null) {
    Row(modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = TapeType.labelStrong, color = Carbon.textHelper, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = TapeType.code01, color = Carbon.textHelper)
    }
}

@Composable
fun Rule(modifier: Modifier = Modifier, color: Color = Carbon.borderSubtle00) {
    HorizontalDivider(modifier, thickness = 1.dp, color = color)
}

enum class TagStyle(val bg: Color, val fg: Color) {
    GRAY(Carbon.tagGrayBg, Carbon.tagGrayFg),
    GREEN(Carbon.tagGreenBg, Carbon.tagGreenFg),
    RED(Carbon.tagRedBg, Carbon.tagRedFg),
    BLUE(Carbon.tagBlueBg, Carbon.tagBlueFg),
    TEAL(Carbon.tagTealBg, Carbon.tagTealFg),
    PURPLE(Carbon.tagPurpleBg, Carbon.tagPurpleFg),
    CYAN(Carbon.tagCyanBg, Carbon.tagCyanFg),
    MAGENTA(Carbon.tagMagentaBg, Carbon.tagMagentaFg),
    WARM(Carbon.tagWarmGrayBg, Carbon.tagWarmGrayFg),
    OUTLINE(Color.Transparent, Carbon.textSecondary)
}

/** Carbon tag: the one rounded element in the system. */
@Composable
fun Tag(text: String, style: TagStyle = TagStyle.GRAY, modifier: Modifier = Modifier, mono: Boolean = false) {
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(style.bg)
            .then(if (style == TagStyle.OUTLINE) Modifier.border(1.dp, Carbon.borderStrong, RoundedCornerShape(12.dp)) else Modifier)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text, style = if (mono) TapeType.numSmall else TapeType.label01, color = style.fg, maxLines = 1)
    }
}

/** Label over a mono value, for stat strips. */
@Composable
fun Stat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    tone: Color = Carbon.textPrimary,
    sub: String? = null,
    large: Boolean = false
) {
    Column(modifier) {
        Text(label, style = TapeType.label01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(value, style = if (large) TapeType.numLarge else TapeType.numMedium, color = tone, maxLines = 1)
        if (sub != null) {
            Spacer(Modifier.height(2.dp))
            Text(sub, style = TapeType.helper01, color = Carbon.textHelper, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A key/value line: label left in secondary text, mono value right. */
@Composable
fun KeyRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    tone: Color = Carbon.textPrimary,
    note: String? = null,
    divider: Boolean = true
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = TapeType.body01, color = Carbon.textSecondary)
                if (note != null) Text(note, style = TapeType.helper01, color = Carbon.textHelper)
            }
            Text(value, style = TapeType.num, color = tone, textAlign = TextAlign.End)
        }
        if (divider) Rule()
    }
}

enum class NoticeKind(val bar: Color) {
    INFO(Carbon.info), SUCCESS(Carbon.success), WARNING(Carbon.warning), ERROR(Carbon.error)
}

/** Carbon inline notification: a layer with a 3dp colour bar on the left. */
@Composable
fun InlineNotice(kind: NoticeKind, title: String, text: String? = null, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Carbon.layer01)
            .border(1.dp, Carbon.borderSubtle01)
    ) {
        Box(Modifier.width(3.dp).heightIn(min = 48.dp).fillMaxHeightCompat().background(kind.bar))
        Column(Modifier.padding(horizontal = Space.lg, vertical = Space.md)) {
            Text(title, style = TapeType.heading01, color = Carbon.textPrimary)
            if (text != null) {
                Spacer(Modifier.height(2.dp))
                Text(text, style = TapeType.body01, color = Carbon.textSecondary)
            }
        }
    }
}

// Rows in an IntrinsicSize-less layout: give the bar the row's height via a matched minimum.
private fun Modifier.fillMaxHeightCompat(): Modifier = this.then(Modifier.height(64.dp))

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    val bg = when {
        !enabled -> Carbon.layer02
        danger -> Carbon.buttonDanger
        else -> Carbon.buttonPrimary
    }
    Box(
        modifier
            .height(48.dp)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Space.lg),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(text, style = TapeType.heading01, color = if (enabled) Carbon.textOnColor else Carbon.textDisabled)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier
            .height(48.dp)
            .background(Carbon.buttonSecondary)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Space.lg),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(text, style = TapeType.heading01, color = if (enabled) Carbon.textOnColor else Carbon.textDisabled)
    }
}

@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, danger: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) {
    val color = if (danger) Carbon.error else Carbon.link
    Row(
        modifier
            .height(48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = TapeType.heading01, color = color)
    }
}

/** Carbon toggle row: label + helper on the left, switch on the right. */
@Composable
fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, helper: String? = null, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.lg, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = TapeType.body01, color = if (enabled) Carbon.textPrimary else Carbon.textDisabled)
            if (helper != null) Text(helper, style = TapeType.helper01, color = Carbon.textHelper)
        }
        Spacer(Modifier.width(Space.lg))
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Carbon.textOnColor, checkedTrackColor = Carbon.success,
                uncheckedThumbColor = Carbon.textSecondary, uncheckedTrackColor = Carbon.layer03,
                uncheckedBorderColor = Carbon.layer03, checkedBorderColor = Carbon.success
            )
        )
    }
}

/** Carbon text input: label above, field-01 ground, single bottom border. */
@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    helper: String? = null,
    numeric: Boolean = false,
    placeholder: String? = null,
    enabled: Boolean = true,
    error: String? = null,
    singleLine: Boolean = true
) {
    Column(modifier) {
        Text(label, style = TapeType.label01, color = Carbon.textHelper)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            singleLine = singleLine,
            isError = error != null,
            textStyle = if (numeric) TapeType.num else TapeType.body01,
            placeholder = placeholder?.let { { Text(it, style = if (numeric) TapeType.num else TapeType.body01, color = Carbon.textPlaceholder) } },
            keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
            shape = RoundedCornerShape(0.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Carbon.field01, unfocusedContainerColor = Carbon.field01,
                disabledContainerColor = Carbon.layer01, errorContainerColor = Carbon.field01,
                focusedBorderColor = Carbon.focus, unfocusedBorderColor = Carbon.borderStrong,
                disabledBorderColor = Carbon.borderSubtle00, errorBorderColor = Carbon.error,
                focusedTextColor = Carbon.textPrimary, unfocusedTextColor = Carbon.textPrimary,
                cursorColor = Carbon.textPrimary
            )
        )
        val helperText = error ?: helper
        if (helperText != null) {
            Spacer(Modifier.height(4.dp))
            Text(helperText, style = TapeType.helper01, color = if (error != null) Carbon.error else Carbon.textHelper)
        }
    }
}

/** A choice between a few values, Carbon content-switcher style. */
@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(40.dp).border(1.dp, Carbon.borderStrong)) {
        options.forEachIndexed { i, (v, label) ->
            val on = v == selected
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidthCompat()
                    .background(if (on) Carbon.layer03 else Color.Transparent)
                    .clickable { onSelect(v) },
                contentAlignment = Alignment.Center
            ) {
                Text(label, style = TapeType.heading01, color = if (on) Carbon.textPrimary else Carbon.textSecondary)
            }
            if (i < options.lastIndex) Box(Modifier.width(1.dp).height(40.dp).background(Carbon.borderStrong))
        }
    }
}

private fun Modifier.fillMaxWidthCompat(): Modifier = this.then(Modifier.height(40.dp))

@Composable
fun EmptyState(title: String, text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xxl)) {
        Text(title, style = TapeType.heading02, color = Carbon.textPrimary)
        Spacer(Modifier.height(Space.sm))
        Text(text, style = TapeType.body01, color = Carbon.textSecondary)
    }
}

/** A small live-status dot. */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).clip(CircleShape).background(color))
}

/** Mono figure whose colour follows its sign. */
@Composable
fun SignedFigure(text: String, value: Double?, style: TextStyle = TapeType.num, modifier: Modifier = Modifier) {
    val tone = when {
        value == null || value.isNaN() -> Carbon.textHelper
        value > 0 -> Carbon.success
        value < 0 -> Carbon.error
        else -> Carbon.textSecondary
    }
    Text(text, style = style, color = tone, modifier = modifier, maxLines = 1)
}

@Composable
fun Muted(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides Carbon.textHelper, content = content)
}

/** A row of stats with equal columns and vertical rules between them. */
@Composable
fun StatStrip(vararg cells: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.lg)) {
        cells.forEach { cell -> Box(Modifier.weight(1f)) { cell() } }
    }
}

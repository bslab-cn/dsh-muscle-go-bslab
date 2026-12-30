@file:OptIn(ExperimentalMaterial3Api::class)

package com.bslab.dshmuscle.ui

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.runtime.State
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** True when the system "remove animations" switch is on; looping motion must stay still then. */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

enum class Tone { Neutral, Primary, Soft, Danger, Wait }

@Composable
private fun toneColors(tone: Tone): Pair<Color, Color> {
    val p = LocalPalette.current
    return when (tone) {
        Tone.Neutral -> p.cardHigh to p.text
        Tone.Primary -> p.accent to p.onAccent
        Tone.Soft -> p.tint to p.accent
        Tone.Danger -> p.dangerSoft to p.danger
        Tone.Wait -> p.amberSoft to p.amber
    }
}

/** Icon button with an exact footprint; never grows beyond [size] and so never overlaps a neighbour. */
@Composable
fun IconBtn(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalPalette.current.text,
    size: Dp = 44.dp,
    iconSize: Dp = 22.dp,
    enabled: Boolean = true,
    background: Color = Color.Transparent,
) {
    val haptics = LocalHaptics.current
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .liquidPress(source, Motion.PRESS_SCALE)
            .size(size)
            .clip(CircleShape)
            .background(background)
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button) { haptics?.tick(); onClick() }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (enabled) tint else tint.copy(alpha = 0.38f), modifier = Modifier.size(iconSize))
    }
}

/** The one button shape of the app. Meaning comes from [tone], not from outlines. */
@Composable
fun SoftButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Neutral,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    height: Dp = 50.dp,
    focused: Boolean = false,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val (bg, fg) = toneColors(tone)
    val source = remember { MutableInteractionSource() }
    val shape = if (height >= 46.dp) Radius.medium else Radius.small
    val usable = enabled && !busy
    Row(
        modifier
            .liquidPress(source, Motion.PRESS_SCALE)
            .heightIn(min = height)
            .clip(shape)
            .background(if (enabled) bg else p.cardHigh)
            .let { if (focused) it.border(2.5.dp, if (tone == Tone.Primary) p.text else fg, shape) else it }
            .clickable(source, LocalIndication.current, enabled = usable, role = Role.Button) { haptics?.click(); onClick() }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val content = if (enabled) fg else p.muted
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), color = content, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        } else if (icon != null) {
            Icon(icon, null, tint = content, modifier = Modifier.size(if (height >= 46.dp) 20.dp else 17.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontSize = if (height >= 46.dp) 16.fsp else MaterialTheme.typography.labelLarge.fontSize,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Text-only action. Quiet by design, still comfortably tappable. */
@Composable
fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = LocalPalette.current.accent,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val haptics = LocalHaptics.current
    val tint = if (enabled) color else LocalPalette.current.muted
    Row(
        modifier
            .heightIn(min = 38.dp)
            .clip(Radius.small)
            .clickable(enabled = enabled, role = Role.Button) { haptics?.tick(); onClick() }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1)
    }
}

/** Small state label. */
@Composable
fun Tag(text: String, tone: Tone = Tone.Neutral, modifier: Modifier = Modifier) {
    val (bg, fg) = toneColors(tone)
    val p = LocalPalette.current
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Medium,
        color = if (tone == Tone.Neutral) p.text2 else fg,
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
fun Hairline(modifier: Modifier = Modifier, start: Dp = 0.dp, end: Dp = 0.dp) {
    HorizontalDivider(modifier.padding(start = start, end = end), thickness = 1.dp, color = LocalPalette.current.stroke)
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.SemiBold,
        color = LocalPalette.current.text2,
        modifier = modifier,
    )
}

// ---- Grouped rows --------------------------------------------------------------------------

class RowGroupScope internal constructor() {
    internal val rows = ArrayList<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) {
        rows += content
    }
}

/** A rounded block of rows separated by hairlines: settings, sheets, details. */
@Composable
fun RowGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    inset: Dp = 16.dp,
    color: Color = LocalPalette.current.card,
    build: RowGroupScope.() -> Unit,
) {
    val p = LocalPalette.current
    val rows = RowGroupScope().apply(build).rows
    if (rows.isEmpty()) return
    Column(modifier.fillMaxWidth()) {
        if (title != null) SectionLabel(title, Modifier.padding(start = 6.dp, bottom = 8.dp))
        Column(Modifier.fillMaxWidth().panel(RoundedCornerShape(20.dp), color)) {
            rows.forEachIndexed { index, row ->
                if (index > 0) Hairline(start = inset)
                row()
            }
        }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = p.muted,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    value: String? = null,
    valueColor: Color = LocalPalette.current.muted,
    titleColor: Color = LocalPalette.current.text,
    iconTint: Color = LocalPalette.current.accent,
    subtitleLines: Int = 3,
    minHeight: Dp = 56.dp,
    chevron: Boolean = false,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .let {
                if (onClick != null || onLongClick != null) {
                    it.combinedClickable(
                        enabled = enabled,
                        onLongClick = onLongClick?.let { l -> { haptics?.click(); l() } },
                        onClick = { haptics?.tick(); onClick?.invoke() },
                    )
                } else it
            }
            .alpha(if (enabled) 1f else 0.5f)
            .padding(start = 16.dp, end = if (chevron) 12.dp else 16.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Normal, fontSize = 16.fsp, color = titleColor)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted,
                    maxLines = subtitleLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 200.dp),
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
        if (chevron) {
            Spacer(Modifier.width(4.dp))
            Icon(Icons.chevron, null, tint = p.muted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
fun AppSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Switch(
        checked = checked,
        onCheckedChange = { haptics?.tick(); onChange(it) },
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = p.onAccent,
            checkedTrackColor = p.accent,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = if (p.isDark) p.text2 else Color.White,
            uncheckedTrackColor = lerp(p.line, p.muted, if (p.isDark) 0.18f else 0.30f),
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    ListRow(
        title = title,
        modifier = modifier,
        icon = icon,
        subtitle = subtitle,
        subtitleLines = 6,
        enabled = enabled,
        onClick = { onChange(!checked) },
    ) { AppSwitch(checked, onChange, enabled) }
}

@Composable
fun <T> SegmentedBar(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(
        modifier
            .clip(Radius.small)
            .background(p.cardHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items.forEach { item ->
            val active = item == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) (if (p.isDark) lerp(p.cardHigh, p.text, 0.14f) else p.card) else Color.Transparent)
                    .selectable(selected = active, role = Role.Tab) { haptics?.tick(); onSelect(item) }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(item),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) p.text else p.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Plain text tabs: the active one is simply darker and heavier. */
@Composable
fun <T> TextTabs(items: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { (key, label) ->
            val active = key == selected
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) p.text else p.muted,
                maxLines = 1,
                modifier = Modifier
                    .clip(Radius.small)
                    .selectable(selected = active, role = Role.Tab) { haptics?.tick(); onSelect(key) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
    }
}

/** Search or filter field without an outline. */
@Composable
fun QuietField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = Icons.search,
    height: Dp = 46.dp,
    imeAction: ImeAction = ImeAction.Search,
    onDone: () -> Unit = {},
) {
    val p = LocalPalette.current
    val style = MaterialTheme.typography.bodyMedium.copy(color = p.text, fontSize = 15.fsp)
    Row(
        modifier
            .heightIn(min = height)
            .clip(Radius.medium)
            .background(p.cardHigh)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = p.muted, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(9.dp))
        }
        Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
            if (value.isEmpty()) Text(placeholder, style = style, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(imeAction = imeAction),
                keyboardActions = KeyboardActions(onSearch = { onDone() }, onDone = { onDone() }, onSend = { onDone() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) IconBtn(Icons.close, "清空", { onChange("") }, tint = p.muted, size = 34.dp, iconSize = 16.dp)
    }
}

/** One-line notice with room for actions. Colour states what it is about; no outline. */
@Composable
fun NoticeBar(
    title: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Neutral,
    body: String? = null,
    icon: ImageVector? = null,
    lines: Int = 3,
    onClick: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val (bg, fg) = toneColors(tone)
    val titleColor = if (tone == Tone.Neutral || tone == Tone.Soft) p.text else fg
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(Radius.medium)
            .background(bg)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(start = 16.dp, end = if (actions != null) 6.dp else 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = titleColor, maxLines = lines, overflow = TextOverflow.Ellipsis)
            if (!body.isNullOrBlank()) {
                Text(body, style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }
        }
        if (actions != null) actions()
    }
}

// ---- Motion and gauges ---------------------------------------------------------------------

/** Water rings spreading from one drop: "the computer is working". Still when animations are off. */
@Composable
fun WaterRipple(
    modifier: Modifier = Modifier,
    color: Color = LocalPalette.current.mint,
    width: Dp = 40.dp,
) {
    val phase = waterPhase()
    Canvas(modifier.size(width, width * 0.6f)) {
        drawWater(color, phase?.value ?: STILL_WATER)
    }
}

private const val STILL_WATER = 0.35f

/** The running phase of the rings, or null while they should hold still. Read it only when drawing. */
@Composable
internal fun waterPhase(running: Boolean = true): State<Float>? {
    if (!running || rememberReducedMotion() || !LocalMotionVisible.current) return null
    val t = rememberInfiniteTransition(label = "water")
    return t.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart), label = "phase")
}

/** One frame of the rings around the middle of this canvas; [scale] draws them back into the centre. */
internal fun DrawScope.drawWater(color: Color, phase: Float, scale: Float = 1f, alpha: Float = 1f) {
    val c = Offset(size.width / 2f, size.height / 2f)
    val maxW = (size.width / 2f - 1.dp.toPx()) * scale
    val ratio = 0.44f
    for (i in 0 until 2) {
        val f = (phase + i * 0.5f) % 1f
        val w = maxW * (0.24f + 0.76f * f)
        val fade = (1f - f) * (if (f < 0.12f) f / 0.12f else 1f)
        drawOval(
            color = color.copy(alpha = 0.75f * fade * alpha),
            topLeft = Offset(c.x - w, c.y - w * ratio),
            size = Size(w * 2f, w * 2f * ratio),
            style = Stroke(width = 1.4.dp.toPx()),
        )
    }
    val core = maxW * 0.24f
    drawOval(color.copy(alpha = color.alpha * alpha), Offset(c.x - core, c.y - core * ratio), Size(core * 2f, core * 2f * ratio))
}

/** Small ring showing forward task completion progress (never turns warning amber/red). */
@Composable
fun ProgressRing(
    fraction: Float,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    color: Color = LocalPalette.current.accent,
) {
    val p = LocalPalette.current
    val value = fraction.coerceIn(0f, 1f)
    Canvas(modifier.size(size)) {
        val w = 2.4.dp.toPx()
        val inset = w / 2f
        val arc = Size(this.size.width - w, this.size.height - w)
        drawArc(lerp(p.line, p.muted, 0.25f), 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(w))
        if (value > 0f) {
            drawArc(color, -90f, 360f * value.coerceAtLeast(0.03f), false, Offset(inset, inset), arc, style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}

/** Small ring showing how full the conversation context is. */
@Composable
fun UsageRing(fraction: Float, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    val p = LocalPalette.current
    val value = fraction.coerceIn(0f, 1f)
    val color = when {
        value > 0.92f -> p.danger
        value > 0.8f -> p.amber
        else -> p.accent
    }
    ProgressRing(fraction = value, modifier = modifier, size = size, color = color)
}

// ---- Sheets and menus ----------------------------------------------------------------------

@Composable
private fun SheetHandle() {
    val p = LocalPalette.current
    Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(lerp(p.line, p.muted, 0.35f)))
    }
}

/**
 * Bottom sheet frame. The body scrolls when it does not fit and [footer] stays visible, so the main
 * action can always be reached, including on a phone held sideways.
 */
@Composable
fun Sheet(
    onDismiss: () -> Unit,
    title: String? = null,
    subtitle: String? = null,
    scroll: Boolean = true,
    headerAction: (@Composable RowScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    val layout = LocalWindowLayout.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = layout.sheetMaxWidthDp?.dp ?: BottomSheetDefaults.SheetMaxWidth,
        shape = RoundedCornerShape(topStart = Radius.l, topEnd = Radius.l),
        containerColor = p.card,
        contentColor = p.text,
        scrimColor = scrimColor(),
        dragHandle = { SheetHandle() },
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = (layout.heightDp * if (layout.isCompactHeight) 0.86f else 0.84f).dp).padding(bottom = 12.dp)) {
            if (title != null) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, color = p.text)
                        if (!subtitle.isNullOrBlank()) {
                            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.text2)
                        }
                    }
                    headerAction?.invoke(this)
                }
            }
            val bodyScroll = rememberScrollState()
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    // Asked while drawing: before the first layout the state claims there is always more below.
                    .let { m -> if (scroll) m.fadeEdges(bottom = 20.dp) { bodyScroll.canScrollForward }.verticalScroll(bodyScroll) else m },
                content = content,
            )
            if (footer != null) {
                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp), content = footer)
            }
        }
    }
}

@Composable
fun scrimColor(): Color = if (LocalPalette.current.isDark) Color(0x9E02070C) else Color(0x6B091420)

@Composable
fun AppMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = if (p.isDark) p.cardHigh else p.card,
        shape = Radius.medium,
        content = content,
    )
}

@Composable
fun MenuRow(icon: ImageVector, text: String, danger: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    DropdownMenuItem(
        text = { Text(text, style = MaterialTheme.typography.bodyMedium, fontSize = 15.fsp, color = if (danger) p.danger else p.text) },
        leadingIcon = { Icon(icon, null, tint = if (danger) p.danger else p.text2, modifier = Modifier.size(20.dp)) },
        onClick = onClick,
    )
}

/** Square tile with an icon above its label, for small sets of equal actions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ActionTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    badge: String? = null,
    enabled: Boolean = true,
    color: Color = LocalPalette.current.cardHigh,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Column(
        modifier
            .clip(Radius.medium)
            .background(color)
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onLongClick = onLongClick,
                onClick = { haptics?.tick(); onClick() },
            )
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            Icon(icon, null, tint = p.accent, modifier = Modifier.size(23.dp))
        }
        Text(
            if (badge == null) label else "$label $badge",
            style = MaterialTheme.typography.labelMedium,
            color = p.text,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Softens a clipped edge so text does not end in half a line. Works over any background. */
fun Modifier.fadeEdges(top: Dp = 0.dp, bottom: Dp = 0.dp, showBottom: () -> Boolean = { true }): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val t = top.toPx()
        val b = if (showBottom()) bottom.toPx() else 0f
        if (t > 0f) {
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = t), size = Size(size.width, t), blendMode = BlendMode.DstIn)
        }
        if (b > 0f) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - b, endY = size.height),
                topLeft = Offset(0f, size.height - b),
                size = Size(size.width, b),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** Spoken description for a control that only shows a drawing. */
fun Modifier.semanticsLabel(label: String): Modifier = semantics { contentDescription = label }

package com.bslab.dshmuscle.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The model, or on the home page the project: the one choice whose name should stay readable. */
data class ComposerPick(val text: String, val label: String, val onClick: () -> Unit)

/** The permission mode. [warn] keeps it amber, as a word or as the icon it shrinks to. */
data class ComposerAccess(val text: String, val label: String, val warn: Boolean, val onClick: () -> Unit)

/** A passing state, shown on its own line only while it holds. */
data class ComposerStatus(val text: String, val label: String, val color: Color, val close: Boolean, val onClick: () -> Unit)

/**
 * Model and permission in whatever room the buttons leave. What fits is decided from the measured
 * widths, so it follows screen width, font size and names alike.
 */
@Composable
internal fun ComposerChoices(model: ComposerPick?, access: ComposerAccess?, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    Layout(
        modifier = modifier,
        content = {
            // Always four children, in this order: model with and without arrow, permission as word and icon.
            for (chevron in listOf(true, false)) {
                if (model == null) Box(Modifier) else ComposerChip(
                    model.text,
                    model.onClick,
                    strong = true,
                    chevron = chevron,
                    label = model.label,
                    maxTextWidth = Dp.Unspecified,
                )
            }
            if (access == null) {
                Box(Modifier)
                Box(Modifier)
            } else {
                val tint = if (access.warn) p.amber else p.text2
                ComposerChip(access.text, access.onClick, color = tint, label = access.label, maxTextWidth = Dp.Unspecified)
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { haptics?.tick(); access.onClick() }
                        .semantics { contentDescription = access.label },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.shield, null, tint = tint, modifier = Modifier.size(19.dp)) }
            }
        },
    ) { measurables, constraints ->
        val widths = measurables.map { it.maxIntrinsicWidth(constraints.maxHeight) }
        val fit = fitChoices(constraints.maxWidth, widths[0], widths[1], widths[2], widths[3])
        val first = measurables[if (fit.chevron) 0 else 1].measure(Constraints(maxWidth = fit.modelWidth))
        val second = measurables[if (fit.accessAsIcon) 3 else 2].measure(Constraints())
        val width = if (constraints.hasFixedWidth) constraints.maxWidth else first.width + second.width
        val height = maxOf(first.height, second.height, constraints.minHeight)
        layout(width, height) {
            first.placeRelative(0, (height - first.height) / 2)
            second.placeRelative(first.width, (height - second.height) / 2)
        }
    }
}

/** Temporary states, wrapping onto further lines rather than hiding any of them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComposerStatusLine(status: List<ComposerStatus>, modifier: Modifier = Modifier) {
    if (status.isEmpty()) return
    FlowRow(modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        status.forEach { s ->
            ComposerChip(s.text, s.onClick, color = s.color, close = s.close, label = s.label, maxTextWidth = Dp.Unspecified)
        }
    }
}

/**
 * How much of the current model's quota is left: the number inside, the arc in proportion. Without a
 * reading it shows a gauge rather than some other figure that would be taken for quota.
 */
@Composable
internal fun QuotaRing(remainPercent: Int?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val ring = quotaRing(remainPercent)
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .liquidPress(source, Motion.PRESS_SCALE)
            .size(38.dp)
            .clip(CircleShape)
            .clickable(source, LocalIndication.current, role = Role.Button) { haptics?.tick(); onClick() }
            .semantics { contentDescription = ring.spoken },
        contentAlignment = Alignment.Center,
    ) {
        if (ring.text == null) {
            Icon(Icons.gauge, null, tint = p.text2, modifier = Modifier.size(21.dp))
            return@Box
        }
        val color = when (ring.level) {
            QuotaLevel.Critical -> p.danger
            QuotaLevel.Low -> p.amber
            else -> p.accent
        }
        Canvas(Modifier.size(30.dp)) {
            val w = 2.4.dp.toPx()
            val inset = Offset(w / 2f, w / 2f)
            val arc = Size(size.width - w, size.height - w)
            drawArc(lerp(p.line, p.muted, 0.25f), 0f, 360f, false, inset, arc, style = Stroke(w))
            if (ring.fraction > 0f) {
                drawArc(color, -90f, 360f * ring.fraction, false, inset, arc, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        // The circle does not grow with the font setting, so neither may the figure beyond what fits in it.
        val wanted = 11.5.fsp
        val ceiling = with(LocalDensity.current) { 12.dp.toSp() }
        Text(
            ring.text,
            style = TextStyle(fontSize = if (wanted.value < ceiling.value) wanted else ceiling, fontWeight = FontWeight.SemiBold),
            color = if (ring.level == QuotaLevel.Critical) p.danger else p.text,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

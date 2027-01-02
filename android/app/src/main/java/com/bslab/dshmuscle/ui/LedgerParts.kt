package com.bslab.dshmuscle.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.AmountKind
import com.bslab.dshmuscle.data.LedgerAmount
import com.bslab.dshmuscle.data.LedgerFormat

/** Platform and family colours. Fixed, not taken from the skin, with a set for light and one for dark grounds. */
object LedgerColors {
    private val neutral = Color(0xFFA09F97)

    private fun base(id: String): Color = when (id.lowercase()) {
        "codex", "openai" -> Color(0xFF668A80)
        "antigravity" -> Color(0xFF6F7FA6)
        "claude" -> Color(0xFFB0894A)
        "dsh" -> Color(0xFF8B7AA8)
        "deepseek" -> Color(0xFF5F86B8)
        "gemini" -> Color(0xFF727D9B)
        else -> neutral
    }

    fun of(id: String, dark: Boolean): Color = base(id).let { if (dark) lerp(it, Color.White, 0.24f) else it }
}

@Composable
fun ledgerColor(id: String): Color = LedgerColors.of(id, LocalPalette.current.isDark)

@Composable
internal fun LedgerHairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(LocalPalette.current.stroke))
}

/** A titled part of the page: hairline above, quiet title, then the content. */
@Composable
internal fun LedgerBlock(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    Column(modifier.fillMaxWidth()) {
        LedgerHairline()
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = p.text2, modifier = Modifier.weight(1f).semantics { heading() })
            trailing?.invoke()
        }
        content()
        Box(Modifier.height(18.dp))
    }
}

/** Folded part. Closed by default; the title row is one large tap target. */
@Composable
internal fun LedgerFold(
    title: String,
    hint: String? = null,
    content: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        LedgerHairline()
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = if (open) "已展开" else "已收起"; contentDescription = "$title，${if (open) "点按收起" else "点按展开"}" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = p.text2, modifier = Modifier.weight(1f))
            if (hint != null && !open) Text(hint, style = MaterialTheme.typography.bodySmall, color = p.muted, modifier = Modifier.padding(end = 10.dp))
            Text(if (open) "收起" else "展开", style = MaterialTheme.typography.labelMedium, color = p.accent)
        }
        if (open) {
            content()
            Box(Modifier.height(14.dp))
        }
    }
}

/** A serif figure with a smaller unit. A leading "≥" marks a floor. */
@Composable
internal fun SerifAmount(
    amount: LedgerAmount,
    size: TextUnit,
    modifier: Modifier = Modifier,
    color: Color = LocalPalette.current.text,
) {
    val unitSize = (size.value * 0.42f).sp
    val text = buildAnnotatedString {
        when (amount.kind) {
            AmountKind.Unknown -> append("未知")
            else -> {
                if (amount.kind == AmountKind.LowerBound) withStyle(SpanStyle(fontSize = unitSize)) { append("≥ ") }
                val a = LedgerFormat.split(amount.value)
                append(a.number)
                if (a.unit.isNotEmpty()) withStyle(SpanStyle(fontSize = unitSize, fontFamily = FontFamily.Default)) { append(LedgerFormat.THIN + a.unit) }
            }
        }
    }
    Text(
        text,
        modifier = modifier,
        color = color,
        maxLines = 1,
        style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Serif, fontSize = size, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
    )
}

@Composable
internal fun LedgerDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).clip(CircleShape).background(color))
}

@Composable
internal fun LedgerLegendRow(
    color: Color,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    secondary: String? = null,
) {
    val p = LocalPalette.current
    Row(modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        LedgerDot(color)
        Box(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = p.text, maxLines = 1)
            if (secondary != null) Text(secondary, style = MaterialTheme.typography.bodySmall, color = p.muted)
        }
        Text(value, style = MaterialTheme.typography.bodyMedium, color = p.text)
    }
}

internal fun DrawScope.drawHatch(topLeft: Offset, size: Size, color: Color, gap: Float = 5f, stroke: Float = 1.4f) {
    if (size.width <= 0f || size.height <= 0f) return
    clipRect(topLeft.x, topLeft.y, topLeft.x + size.width, topLeft.y + size.height) {
        drawRect(color.copy(alpha = 0.16f), topLeft, size)
        var x = -size.height
        while (x < size.width) {
            drawLine(
                color,
                Offset(topLeft.x + x, topLeft.y + size.height),
                Offset(topLeft.x + x + size.height, topLeft.y),
                strokeWidth = stroke,
            )
            x += gap
        }
    }
}

/** A thin share bar: solid part, then a hatched part for archive. Fractions are of the track. */
@Composable
internal fun LedgerBar(
    solid: Float,
    hatched: Float,
    color: Color,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 4.dp,
) {
    val p = LocalPalette.current
    Canvas(modifier.fillMaxWidth().height(height)) {
        drawRect(p.stroke.copy(alpha = 0.55f), Offset.Zero, size)
        val s = (solid.coerceIn(0f, 1f)) * size.width
        val h = (hatched.coerceIn(0f, 1f)) * size.width
        drawRect(color, Offset.Zero, Size(s, size.height))
        if (h > 0f) drawHatch(Offset(s, 0f), Size(minOf(h, size.width - s), size.height), color, gap = 4f, stroke = 1.2f)
    }
}

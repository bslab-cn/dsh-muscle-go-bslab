package com.bslab.dshmuscle.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.bslab.dshmuscle.data.CustomThemePack
import java.io.File

@Immutable
data class BackdropMedia(val file: File, val opacity: Float, val isVideo: Boolean = false)

val LocalBackdropMedia = staticCompositionLocalOf<BackdropMedia?> { null }

/** Hand-tuned companions of a palette. Palettes without them derive every tone from the base colours. */
@Immutable
data class Tones(
    val text2: Color,
    val onAccent: Color,
    val tint: Color,
    val mintSoft: Color,
    val amberSoft: Color,
    val dangerSoft: Color,
    val drawer: Color,
    val hero: List<Color>,
)

/**
 * App colours. Rules: one main colour ([accent]); [mint], [amber] and [danger] only ever describe a
 * state (running, waiting for the person, destructive), never decoration.
 */
@Immutable
data class Palette(
    /** Page background. */
    val ink: Color,
    val glowA: Color,
    val glowB: Color,
    /** Raised surface: sheets, composer, grouped lists. */
    val card: Color,
    /** Quiet fill: search field, neutral buttons, code of a command. */
    val cardHigh: Color,
    /** Hairline. Use as is; never re-apply alpha, translucent strokes would turn into dark lines. */
    val stroke: Color,
    val text: Color,
    /** Third-level text: times and hints. */
    val muted: Color,
    val accent: Color,
    val mint: Color,
    val amber: Color,
    val danger: Color,
    val userBubble: Color,
    val onUserBubble: Color,
    val code: Color,
    private val tones: Tones? = null,
) {
    val isDark: Boolean = card.luminance() < 0.28f

    /** Second-level text: subtitles and quiet icons. */
    val text2: Color = tones?.text2 ?: lerp(muted, text, 0.34f)
    val onAccent: Color = tones?.onAccent ?: readableOn(accent)

    /** Selected rows and soft highlights of the main colour. */
    val tint: Color = tones?.tint ?: accent.copy(alpha = if (isDark) 0.20f else 0.13f).compositeOver(card)
    val mintSoft: Color = tones?.mintSoft ?: mint.copy(alpha = if (isDark) 0.18f else 0.13f).compositeOver(card)
    val amberSoft: Color = tones?.amberSoft ?: amber.copy(alpha = if (isDark) 0.18f else 0.14f).compositeOver(card)
    val dangerSoft: Color = tones?.dangerSoft ?: danger.copy(alpha = if (isDark) 0.18f else 0.12f).compositeOver(card)

    /** Side drawer; one step above the page in the dark so it reads as a layer. */
    val drawer: Color = tones?.drawer ?: if (isDark) lerp(ink, card, 0.55f) else ink

    /** Four stops of the home header, centre to edge. Always dark so white text and the tail stay clear. */
    val hero: List<Color> = tones?.hero ?: heroFrom(accent)

    /** Hairline without transparency, for places that cannot blend. */
    val line: Color = if (stroke.alpha < 1f) stroke.compositeOver(card) else stroke

    /**
     * The same palette with small text colours nudged until they reach WCAG AA on every surface.
     * Hand-tuned palettes pass unchanged; imported theme packs become readable without editing them.
     */
    fun legible(): Palette {
        if (tones != null) return this
        val surfaces = listOf(ink, card, cardHigh.compositeOver(card))
        val next = copy(
            muted = muted.readableAgainst(surfaces),
            accent = accent.readableAgainst(surfaces),
            mint = mint.readableAgainst(surfaces),
            amber = amber.readableAgainst(surfaces),
            danger = danger.readableAgainst(surfaces),
        )
        return if (next == this) this else next
    }

    private companion object {
        fun readableOn(bg: Color): Color {
            val solid = bg.copy(alpha = 1f)
            return if (contrastRatio(Color.White, solid) >= 4.5f) Color.White else lerp(solid, Color.Black, 0.82f)
        }

        fun heroFrom(accent: Color): List<Color> {
            // Bring light accents (dark themes) down to a comparable depth first.
            var base = accent.copy(alpha = 1f)
            var guard = 0
            while (base.luminance() > 0.10f && guard++ < 24) base = lerp(base, Color.Black, 0.08f)
            return listOf(
                lerp(base, Color.White, 0.06f),
                lerp(base, Color.Black, 0.22f),
                lerp(base, Color.Black, 0.50f),
                lerp(base, Color.Black, 0.64f),
            )
        }
    }
}

fun contrastRatio(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

/** Moves a text colour towards black or white, keeping its hue, until it clears [min] everywhere. */
fun Color.readableAgainst(surfaces: List<Color>, min: Float = 4.5f): Color {
    val solid = surfaces.map { it.copy(alpha = 1f) }
    if (solid.all { contrastRatio(this, it) >= min }) return this
    val target = if (solid.map { it.luminance() }.average() > 0.4) Color.Black else Color.White
    var t = 0f
    while (t < 1f) {
        t += 0.04f
        val c = lerp(this, target, t.coerceAtMost(1f))
        if (solid.all { contrastRatio(c, it) >= min }) return c
    }
    return target
}

enum class ThemeMode(val key: String, val label: String) {
    System("system", "自动"),
    Light("light", "浅色"),
    Dark("dark", "深色");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: System
    }
}

enum class FontScale(val key: String, val label: String, val factor: Float) {
    Compact("small", "小", 0.92f),
    Normal("normal", "标准", 1.0f),
    Large("large", "大", 1.12f),
    Huge("huge", "特大", 1.26f);

    companion object {
        fun fromKey(key: String?): FontScale = entries.firstOrNull { it.key == key } ?: Normal
    }
}

/** Corner radii. Three steps only, so shapes stay related across the app. */
object Radius {
    val s = 12.dp
    val m = 16.dp
    val l = 26.dp

    val small = RoundedCornerShape(s)
    val medium = RoundedCornerShape(m)
    val large = RoundedCornerShape(l)
}

/** Built-in looks. [Sea] is taken from the whale-tail icon and is the default. */
enum class ThemePreset(
    val key: String,
    val label: String,
    val light: Palette,
    val dark: Palette,
) {
    Sea(
        key = "sea",
        label = "深海",
        light = Palette(
            ink = Color(0xFFF4F7F9),
            glowA = Color.Transparent,
            glowB = Color.Transparent,
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFE9EFF4),
            stroke = Color(0xFFE0E7ED),
            text = Color(0xFF0E2137),
            muted = Color(0xFF566A7E),
            accent = Color(0xFF15597F),
            mint = Color(0xFF0B716D),
            amber = Color(0xFF8F5509),
            danger = Color(0xFFB92D3D),
            userBubble = Color(0xFFD9E9F3),
            onUserBubble = Color(0xFF0E2137),
            code = Color(0xFFEBF0F4),
            tones = Tones(
                text2 = Color(0xFF48607A),
                onAccent = Color(0xFFFFFFFF),
                tint = Color(0xFFDCEBF4),
                mintSoft = Color(0xFFDCF0EE),
                amberSoft = Color(0xFFFBEED9),
                dangerSoft = Color(0xFFFBE3E5),
                drawer = Color(0xFFF4F7F9),
                hero = SeaHero,
            ),
        ),
        dark = Palette(
            ink = Color(0xFF0A1826),
            glowA = Color.Transparent,
            glowB = Color.Transparent,
            card = Color(0xFF122638),
            cardHigh = Color(0xFF1A3247),
            stroke = Color(0xFF1E364A),
            text = Color(0xFFE7F0F7),
            muted = Color(0xFF93A7B9),
            accent = Color(0xFF8FCDE8),
            mint = Color(0xFF62D2C6),
            amber = Color(0xFFF0BA70),
            danger = Color(0xFFFF929A),
            userBubble = Color(0xFF18394F),
            onUserBubble = Color(0xFFE7F0F7),
            code = Color(0xFF0E2030),
            tones = Tones(
                text2 = Color(0xFFA9BCCC),
                onAccent = Color(0xFF07243A),
                tint = Color(0xFF17384F),
                mintSoft = Color(0xFF153B3E),
                amberSoft = Color(0xFF33291A),
                dangerSoft = Color(0xFF3B1F28),
                drawer = Color(0xFF0F2233),
                hero = SeaHero,
            ),
        ),
    ),
    Mist(
        key = "mist",
        label = "雾蓝",
        light = Palette(
            ink = Color(0xFFF4F6FB),
            glowA = Color(0x145A73D8),
            glowB = Color(0x0F7CA8E8),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFECEFF7),
            stroke = Color(0x14000000),
            text = Color(0xFF151923),
            muted = Color(0xFF697286),
            accent = Color(0xFF4F67D8),
            mint = Color(0xFF1FA67F),
            amber = Color(0xFFC98712),
            danger = Color(0xFFD64553),
            userBubble = Color(0xFFE3E7F9),
            onUserBubble = Color(0xFF151923),
            code = Color(0xFFEEF1F8),
        ),
        dark = Palette(
            ink = Color(0xFF0D1017),
            glowA = Color(0x188EA2FF),
            glowB = Color(0x106FE3C1),
            card = Color(0xFF151A24),
            cardHigh = Color(0xFF1E2534),
            stroke = Color(0x1FFFFFFF),
            text = Color(0xFFE9ECF3),
            muted = Color(0xFF8C95A8),
            accent = Color(0xFF8EA2FF),
            mint = Color(0xFF6FE3C1),
            amber = Color(0xFFF5C06B),
            danger = Color(0xFFFF7A85),
            userBubble = Color(0xFF28334E),
            onUserBubble = Color(0xFFEBF0FF),
            code = Color(0xFF0A0D13),
        ),
    ),
    Daiqing(
        key = "daiqing",
        label = "黛青",
        light = Palette(
            ink = Color(0xFFF2F6F9),
            glowA = Color(0x15366A8B),
            glowB = Color(0x0FC7D0EC),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFE7EFF5),
            stroke = Color(0x140E2536),
            text = Color(0xFF12212E),
            muted = Color(0xFF5D7285),
            accent = Color(0xFF2D6A8E),
            mint = Color(0xFF1F9A7E),
            amber = Color(0xFFC48118),
            danger = Color(0xFFD14552),
            userBubble = Color(0xFFDDE7ED),
            onUserBubble = Color(0xFF12212E),
            code = Color(0xFFEBF1F6),
        ),
        dark = Palette(
            ink = Color(0xFF0C1218),
            glowA = Color(0x18466E88),
            glowB = Color(0x11444C66),
            card = Color(0xFF131C24),
            cardHigh = Color(0xFF1B2834),
            stroke = Color(0x1FD5E3ED),
            text = Color(0xFFE5EEF5),
            muted = Color(0xFF8599AA),
            accent = Color(0xFF82B8D8),
            mint = Color(0xFF6BD8BD),
            amber = Color(0xFFF0BC68),
            danger = Color(0xFFFF7A85),
            userBubble = Color(0xFF223747),
            onUserBubble = Color(0xFFE5F1FA),
            code = Color(0xFF090E13),
        ),
    ),
    Dusk(
        key = "dusk",
        label = "暮紫",
        light = Palette(
            ink = Color(0xFFF7F5FA),
            glowA = Color(0x16C8BDE1),
            glowB = Color(0x12E6C7D7),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFEEEAF6),
            stroke = Color(0x142A1E3D),
            text = Color(0xFF1E1828),
            muted = Color(0xFF716684),
            accent = Color(0xFF726291),
            mint = Color(0xFF279A7C),
            amber = Color(0xFFC5821B),
            danger = Color(0xFFD2485B),
            userBubble = Color(0xFFE8E6ED),
            onUserBubble = Color(0xFF1E1828),
            code = Color(0xFFF1EEF7),
        ),
        dark = Palette(
            ink = Color(0xFF110E17),
            glowA = Color(0x186D6284),
            glowB = Color(0x125F4353),
            card = Color(0xFF1A1623),
            cardHigh = Color(0xFF252032),
            stroke = Color(0x1FE2DEEC),
            text = Color(0xFFEDEAF5),
            muted = Color(0xFF968CA8),
            accent = Color(0xFFB8ABD2),
            mint = Color(0xFF72D9BE),
            amber = Color(0xFFF2BE6E),
            danger = Color(0xFFFF7D8D),
            userBubble = Color(0xFF332D42),
            onUserBubble = Color(0xFFF0ECF9),
            code = Color(0xFF0D0B12),
        ),
    ),
    Turquoise(
        key = "turquoise",
        label = "松石",
        light = Palette(
            ink = Color(0xFFF2F8F7),
            glowA = Color(0x16A3CEC8),
            glowB = Color(0x11B9D7E3),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFE5F0EE),
            stroke = Color(0x140D2B27),
            text = Color(0xFF102422),
            muted = Color(0xFF597774),
            accent = Color(0xFF34766F),
            mint = Color(0xFF1E9B74),
            amber = Color(0xFFC28219),
            danger = Color(0xFFD24652),
            userBubble = Color(0xFFDFE9E8),
            onUserBubble = Color(0xFF102422),
            code = Color(0xFFEAF3F1),
        ),
        dark = Palette(
            ink = Color(0xFF0B1312),
            glowA = Color(0x1847726D),
            glowB = Color(0x1134525E),
            card = Color(0xFF121E1D),
            cardHigh = Color(0xFF1A2B29),
            stroke = Color(0x1FD6E5E2),
            text = Color(0xFFE5F0EE),
            muted = Color(0xFF839E9B),
            accent = Color(0xFF8DBEB7),
            mint = Color(0xFF6CD9B4),
            amber = Color(0xFFEFBD6B),
            danger = Color(0xFFFF7A85),
            userBubble = Color(0xFF213835),
            onUserBubble = Color(0xFFE5F5F2),
            code = Color(0xFF080E0D),
        ),
    ),
    Amber(
        key = "amber",
        label = "琥珀",
        light = Palette(
            ink = Color(0xFFFAF6F0),
            glowA = Color(0x16DCBE9D),
            glowB = Color(0x11EAC8C1),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFF3EAE0),
            stroke = Color(0x1433210D),
            text = Color(0xFF241B11),
            muted = Color(0xFF7D6B58),
            accent = Color(0xFF8D6636),
            mint = Color(0xFF27926F),
            amber = Color(0xFFB57214),
            danger = Color(0xFFC9444B),
            userBubble = Color(0xFFEDE7DF),
            onUserBubble = Color(0xFF241B11),
            code = Color(0xFFF4EDE4),
        ),
        dark = Palette(
            ink = Color(0xFF14110D),
            glowA = Color(0x187F6343),
            glowB = Color(0x1164443D),
            card = Color(0xFF1D1813),
            cardHigh = Color(0xFF2A231B),
            stroke = Color(0x1FEADFD3),
            text = Color(0xFFF2ECE4),
            muted = Color(0xFFA09282),
            accent = Color(0xFFCCAC87),
            mint = Color(0xFF76CFAF),
            amber = Color(0xFFF0B764),
            danger = Color(0xFFFF7E85),
            userBubble = Color(0xFF392E22),
            onUserBubble = Color(0xFFF6EFE6),
            code = Color(0xFF0F0C09),
        ),
    ),
    Paper(
        key = "paper",
        label = "纸墨",
        light = Palette(
            ink = Color(0xFFF7F4EE),
            glowA = Color(0x15D7A790),
            glowB = Color(0x11ECD4A9),
            card = Color(0xFFFFFDF9),
            cardHigh = Color(0xFFEEE9DF),
            stroke = Color(0x16261B14),
            text = Color(0xFF1F1915),
            muted = Color(0xFF786B61),
            accent = Color(0xFFA34833),
            mint = Color(0xFF2A8A6A),
            amber = Color(0xFFB87416),
            danger = Color(0xFFC43B3B),
            userBubble = Color(0xFFF0E2DE),
            onUserBubble = Color(0xFF1F1915),
            code = Color(0xFFF1ECE3),
        ),
        dark = Palette(
            ink = Color(0xFF141210),
            glowA = Color(0x17845442),
            glowB = Color(0x10624939),
            card = Color(0xFF1D1A17),
            cardHigh = Color(0xFF292420),
            stroke = Color(0x1FF1DFD5),
            text = Color(0xFFF3ECE6),
            muted = Color(0xFF9F9288),
            accent = Color(0xFFE4A58C),
            mint = Color(0xFF79CFAF),
            amber = Color(0xFFF0BC6A),
            danger = Color(0xFFFF7B7B),
            userBubble = Color(0xFF3C2B25),
            onUserBubble = Color(0xFFF9EFEA),
            code = Color(0xFF0F0D0B),
        ),
    ),
    Graphite(
        key = "graphite",
        label = "石墨",
        light = Palette(
            ink = Color(0xFFF4F5F7),
            glowA = Color(0x10BBBEC3),
            glowB = Color(0x0DCCD0D6),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFE8EAEF),
            stroke = Color(0x14000000),
            text = Color(0xFF16181C),
            muted = Color(0xFF686D78),
            accent = Color(0xFF2C2E32),
            mint = Color(0xFF1F9A75),
            amber = Color(0xFFC28116),
            danger = Color(0xFFD2434F),
            userBubble = Color(0xFFDDDEDE),
            onUserBubble = Color(0xFF16181C),
            code = Color(0xFFECEEF2),
        ),
        dark = Palette(
            ink = Color(0xFF0E0F12),
            glowA = Color(0x12616368),
            glowB = Color(0x0E4A4D52),
            card = Color(0xFF16181C),
            cardHigh = Color(0xFF21242A),
            stroke = Color(0x1FDEE1E7),
            text = Color(0xFFECEEF2),
            muted = Color(0xFF8E939E),
            accent = Color(0xFFE5E8ED),
            mint = Color(0xFF6FD8B6),
            amber = Color(0xFFF0BC68),
            danger = Color(0xFFFF7A85),
            userBubble = Color(0xFF2D3037),
            onUserBubble = Color(0xFFF1F3F7),
            code = Color(0xFF0A0B0D),
        ),
    );

    companion object {
        val Default = Sea
        fun fromKey(key: String?): ThemePreset = entries.firstOrNull { it.key == key } ?: Default
    }
}

private val SeaHero = listOf(Color(0xFF1B5878), Color(0xFF123F5C), Color(0xFF0C2539), Color(0xFF0A1826))

val LocalPalette = staticCompositionLocalOf { ThemePreset.Default.dark }

/** Dark companion of the current look: the stage behind pictures, video, documents and the remote desktop. */
val LocalStagePalette = staticCompositionLocalOf { ThemePreset.Default.dark }

private fun Palette.asStage(): Palette =
    copy(ink = lerp(ink.copy(alpha = 1f), Color.Black, 0.40f), glowA = Color.Transparent, glowB = Color.Transparent)

val Mono = FontFamily.Monospace

/** The in-app text size setting. Everything sized in sp must go through it or [MaterialTheme.typography]. */
val LocalFontFactor = staticCompositionLocalOf { 1f }

/** Text size that follows the in-app text size setting. */
val Number.fsp: TextUnit
    @Composable
    @ReadOnlyComposable
    get() = (toFloat() * LocalFontFactor.current).sp

/** Digits and Latin labels take the same line box as Chinese ones, so neighbours share a baseline. */
private val EvenLines = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun appTypography(f: Float): Typography {
    fun style(size: Float, line: Float, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) = TextStyle(
        fontSize = (size * f).sp,
        lineHeight = (line * f).sp,
        fontWeight = weight,
        letterSpacing = spacing.sp,
        lineHeightStyle = EvenLines,
    )
    return Typography(
        displayLarge = style(40f, 50f, FontWeight.SemiBold),
        displayMedium = style(34f, 44f, FontWeight.SemiBold),
        displaySmall = style(28f, 38f, FontWeight.Bold),
        headlineLarge = style(28f, 38f, FontWeight.SemiBold),
        headlineMedium = style(25f, 34f, FontWeight.SemiBold),
        headlineSmall = style(21f, 28f, FontWeight.SemiBold),
        titleLarge = style(19f, 26f, FontWeight.SemiBold),
        titleMedium = style(16.5f, 23f, FontWeight.SemiBold),
        titleSmall = style(15f, 21f, FontWeight.Medium),
        bodyLarge = style(16f, 26.5f),
        bodyMedium = style(14.5f, 21.5f),
        bodySmall = style(13f, 19f),
        labelLarge = style(14.5f, 20f, FontWeight.SemiBold),
        labelMedium = style(12.5f, 17.5f),
        labelSmall = style(11.5f, 16f),
    )
}

/** Lets a full-bleed screen (the dark home header) ask for light status bar icons. */
@Stable
class SystemBarsState {
    internal var lightStatusIconsRequests by mutableStateOf(0)
    internal var lightNavigationIconsRequests by mutableStateOf(0)
}

val LocalSystemBars = staticCompositionLocalOf { SystemBarsState() }

/** While composed and [active], status bar icons are drawn light regardless of the theme; [navigation] adds the bottom bar. */
@Composable
fun LightStatusBarIcons(active: Boolean, navigation: Boolean = false) {
    val bars = LocalSystemBars.current
    DisposableEffect(bars, active, navigation) {
        if (active) bars.lightStatusIconsRequests++
        if (active && navigation) bars.lightNavigationIconsRequests++
        onDispose {
            if (active) bars.lightStatusIconsRequests--
            if (active && navigation) bars.lightNavigationIconsRequests--
        }
    }
}

/** Material widgets (menus, fields, dialogs) follow the same palette as everything drawn by hand. */
internal fun materialScheme(p: Palette, dark: Boolean): ColorScheme =
    (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.tint,
        onPrimaryContainer = p.text,
        secondary = p.accent,
        onSecondary = p.onAccent,
        secondaryContainer = p.tint,
        onSecondaryContainer = p.text,
        tertiary = p.mint,
        tertiaryContainer = p.mintSoft,
        background = p.ink,
        onBackground = p.text,
        surface = p.card,
        onSurface = p.text,
        surfaceVariant = p.cardHigh,
        onSurfaceVariant = p.text2,
        surfaceTint = Color.Transparent,
        surfaceBright = p.card,
        surfaceDim = p.ink,
        surfaceContainerLowest = p.card,
        surfaceContainerLow = p.card,
        surfaceContainer = p.card,
        surfaceContainerHigh = p.card,
        surfaceContainerHighest = p.cardHigh,
        outline = lerp(p.line, p.muted, 0.35f),
        outlineVariant = p.line,
        error = p.danger,
        errorContainer = p.dangerSoft,
        inverseSurface = if (dark) p.text else lerp(p.text, Color.Black, 0.12f),
        inverseOnSurface = if (dark) p.ink else Color.White,
    )

@Composable
fun PocketTheme(
    mode: ThemeMode = ThemeMode.System,
    preset: ThemePreset = ThemePreset.Default,
    customPack: CustomThemePack? = null,
    fontScale: FontScale = FontScale.Normal,
    glassTranslucency: Float = 0.55f,
    backdropVividness: Float = 0.90f,
    touchRippleEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
    }
    val raw = when {
        customPack != null -> if (dark) customPack.dark else customPack.light
        else -> if (dark) preset.dark else preset.light
    }
    val p = remember(raw) { raw.legible() }
    val stageRaw = customPack?.dark ?: preset.dark
    val stage = remember(stageRaw) { stageRaw.legible().asStage() }
    val selectedFile = customPack?.let { if (dark) it.backdropDark else it.backdropLight }
    val selectedOpacity = customPack?.let {
        val base = if (dark) it.backdropOpacityDark else it.backdropOpacityLight
        (base * backdropVividness).coerceIn(0.15f, 1.0f)
    } ?: 0f
    val media = remember(selectedFile, selectedOpacity, dark) {
        selectedFile?.takeIf { it.exists() }?.let { file ->
            BackdropMedia(
                file = file,
                // Dark text needs a brighter ground than most pictures offer: light themes keep a thin veil.
                opacity = if (dark) selectedOpacity else selectedOpacity * 0.86f,
                isVideo = file.extension.lowercase() == "mp4",
            )
        }
    }
    val glassStyle = GlassStyle(
        active = customPack?.isGlass == true && media != null,
        translucency = glassTranslucency.coerceIn(0f, 1f),
        dark = dark,
        rippleEnabled = touchRippleEnabled,
    )
    val scheme = remember(p, dark) { materialScheme(p, dark) }
    val type = remember(fontScale) { appTypography(fontScale.factor) }
    val bars = remember { SystemBarsState() }
    val view = LocalView.current
    if (!view.isInEditMode) {
        val lightIcons = dark || bars.lightStatusIconsRequests > 0
        val lightNavigation = dark || bars.lightNavigationIconsRequests > 0
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !lightIcons
                isAppearanceLightNavigationBars = !lightNavigation
            }
        }
    }
    CompositionLocalProvider(
        LocalPalette provides p,
        LocalStagePalette provides stage,
        LocalBackdropMedia provides media,
        LocalGlassStyle provides glassStyle,
        LocalFontFactor provides fontScale.factor,
        LocalSystemBars provides bars,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = type,
            shapes = Shapes(
                extraSmall = Radius.small,
                small = Radius.small,
                medium = Radius.medium,
                large = RoundedCornerShape(20.dp),
                extraLarge = Radius.large,
            ),
            content = content,
        )
    }
}

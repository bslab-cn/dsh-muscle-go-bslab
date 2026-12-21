package com.bslab.dshmuscle.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.bslab.dshmuscle.data.CustomThemePack
import java.io.File

@Immutable
data class BackdropMedia(val file: File, val opacity: Float, val isVideo: Boolean = false)

val LocalBackdropMedia = staticCompositionLocalOf<BackdropMedia?> { null }

@Immutable
data class Palette(
    val ink: Color,
    val glowA: Color,
    val glowB: Color,
    val card: Color,
    val cardHigh: Color,
    val stroke: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val mint: Color,
    val amber: Color,
    val danger: Color,
    val userBubble: Color,
    val onUserBubble: Color,
    val code: Color,
)

enum class ThemeMode(val key: String, val label: String) {
    System("system", "自动"),
    Light("light", "浅色"),
    Dark("dark", "深色");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: System
    }
}

enum class FontScale(val key: String, val label: String, val factor: Float) {
    Compact("small", "小", 0.90f),
    Normal("normal", "标准", 1.0f),
    Large("large", "大", 1.12f);

    companion object {
        fun fromKey(key: String?): FontScale = entries.firstOrNull { it.key == key } ?: Normal
    }
}

/** Curated color themes inspired by DSH Go's OKLCH accent library. */
enum class ThemePreset(
    val key: String,
    val label: String,
    val light: Palette,
    val dark: Palette,
) {
    Mist(
        key = "mist",
        label = "雾蓝",
        light = Palette(
            ink = Color(0xFFF4F6FB),
            glowA = Color(0x285A73D8),
            glowB = Color(0x1E7CA8E8),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFECEFF7),
            stroke = Color(0x14000000),
            text = Color(0xFF151923),
            muted = Color(0xFF697286),
            accent = Color(0xFF4F67D8),
            mint = Color(0xFF1FA67F),
            amber = Color(0xFFC98712),
            danger = Color(0xFFD64553),
            userBubble = Color(0xFF4F67D8),
            onUserBubble = Color(0xFFFFFFFF),
            code = Color(0xFFEEF1F8),
        ),
        dark = Palette(
            ink = Color(0xFF0D1017),
            glowA = Color(0x308EA2FF),
            glowB = Color(0x206FE3C1),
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
            glowA = Color(0x2A366A8B),
            glowB = Color(0x1EC7D0EC),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFE7EFF5),
            stroke = Color(0x140E2536),
            text = Color(0xFF12212E),
            muted = Color(0xFF5D7285),
            accent = Color(0xFF2D6A8E),
            mint = Color(0xFF1F9A7E),
            amber = Color(0xFFC48118),
            danger = Color(0xFFD14552),
            userBubble = Color(0xFF2D6A8E),
            onUserBubble = Color(0xFFFFFFFF),
            code = Color(0xFFEBF1F6),
        ),
        dark = Palette(
            ink = Color(0xFF0C1218),
            glowA = Color(0x30466E88),
            glowB = Color(0x22444C66),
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
            glowA = Color(0x2CC8BDE1),
            glowB = Color(0x24E6C7D7),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFEEEAF6),
            stroke = Color(0x142A1E3D),
            text = Color(0xFF1E1828),
            muted = Color(0xFF716684),
            accent = Color(0xFF726291),
            mint = Color(0xFF279A7C),
            amber = Color(0xFFC5821B),
            danger = Color(0xFFD2485B),
            userBubble = Color(0xFF726291),
            onUserBubble = Color(0xFFFFFFFF),
            code = Color(0xFFF1EEF7),
        ),
        dark = Palette(
            ink = Color(0xFF110E17),
            glowA = Color(0x306D6284),
            glowB = Color(0x245F4353),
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
            glowA = Color(0x2CA3CEC8),
            glowB = Color(0x22B9D7E3),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFE5F0EE),
            stroke = Color(0x140D2B27),
            text = Color(0xFF102422),
            muted = Color(0xFF597774),
            accent = Color(0xFF34766F),
            mint = Color(0xFF1E9B74),
            amber = Color(0xFFC28219),
            danger = Color(0xFFD24652),
            userBubble = Color(0xFF34766F),
            onUserBubble = Color(0xFFFFFFFF),
            code = Color(0xFFEAF3F1),
        ),
        dark = Palette(
            ink = Color(0xFF0B1312),
            glowA = Color(0x3047726D),
            glowB = Color(0x2234525E),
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
            glowA = Color(0x2CDCBE9D),
            glowB = Color(0x22EAC8C1),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFF3EAE0),
            stroke = Color(0x1433210D),
            text = Color(0xFF241B11),
            muted = Color(0xFF7D6B58),
            accent = Color(0xFF8D6636),
            mint = Color(0xFF27926F),
            amber = Color(0xFFB57214),
            danger = Color(0xFFC9444B),
            userBubble = Color(0xFF8D6636),
            onUserBubble = Color(0xFFFFFFFF),
            code = Color(0xFFF4EDE4),
        ),
        dark = Palette(
            ink = Color(0xFF14110D),
            glowA = Color(0x307F6343),
            glowB = Color(0x2264443D),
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
            glowA = Color(0x2AD7A790),
            glowB = Color(0x22ECD4A9),
            card = Color(0xFFFFFDF9),
            cardHigh = Color(0xFFEEE9DF),
            stroke = Color(0x16261B14),
            text = Color(0xFF1F1915),
            muted = Color(0xFF786B61),
            accent = Color(0xFFA34833),
            mint = Color(0xFF2A8A6A),
            amber = Color(0xFFB87416),
            danger = Color(0xFFC43B3B),
            userBubble = Color(0xFFA34833),
            onUserBubble = Color(0xFFFFFFFF),
            code = Color(0xFFF1ECE3),
        ),
        dark = Palette(
            ink = Color(0xFF141210),
            glowA = Color(0x2E845442),
            glowB = Color(0x20624939),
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
            glowA = Color(0x20BBBEC3),
            glowB = Color(0x1ACCD0D6),
            card = Color(0xFFFFFFFF),
            cardHigh = Color(0xFFE8EAEF),
            stroke = Color(0x14000000),
            text = Color(0xFF16181C),
            muted = Color(0xFF686D78),
            accent = Color(0xFF2C2E32),
            mint = Color(0xFF1F9A75),
            amber = Color(0xFFC28116),
            danger = Color(0xFFD2434F),
            userBubble = Color(0xFF2C2E32),
            onUserBubble = Color(0xFFFFFFFF),
            code = Color(0xFFECEEF2),
        ),
        dark = Palette(
            ink = Color(0xFF0E0F12),
            glowA = Color(0x24616368),
            glowB = Color(0x1C4A4D52),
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
        fun fromKey(key: String?): ThemePreset = entries.firstOrNull { it.key == key } ?: Mist
    }
}

val LocalPalette = staticCompositionLocalOf { ThemePreset.Mist.dark }

val Mono = FontFamily.Monospace

@Composable
fun PocketTheme(
    mode: ThemeMode = ThemeMode.System,
    preset: ThemePreset = ThemePreset.Mist,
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
    val p = when {
        customPack != null -> if (dark) customPack.dark else customPack.light
        else -> if (dark) preset.dark else preset.light
    }
    val selectedFile = customPack?.let { if (dark) it.backdropDark else it.backdropLight }
    val selectedOpacity = customPack?.let {
        val base = if (dark) it.backdropOpacityDark else it.backdropOpacityLight
        (base * backdropVividness).coerceIn(0.15f, 1.0f)
    } ?: 0f
    val media = selectedFile?.takeIf { it.exists() }?.let { file ->
        BackdropMedia(
            file = file,
            opacity = selectedOpacity,
            isVideo = file.extension.lowercase() == "mp4",
        )
    }
    val glassStyle = GlassStyle(
        active = customPack?.isGlass == true && media != null,
        translucency = glassTranslucency.coerceIn(0f, 1f),
        dark = dark,
        rippleEnabled = touchRippleEnabled,
    )
    val scheme = if (dark) {
        darkColorScheme(primary = p.accent, onPrimary = p.ink, background = p.ink, surface = p.card, onSurface = p.text, error = p.danger)
    } else {
        lightColorScheme(primary = p.accent, onPrimary = Color.White, background = p.ink, surface = p.card, onSurface = p.text, error = p.danger)
    }
    val f = fontScale.factor
    val type = Typography(
        headlineMedium = TextStyle(fontSize = (24f * f).sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
        titleLarge = TextStyle(fontSize = (18f * f).sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = (15f * f).sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = (15f * f).sp, lineHeight = (22f * f).sp),
        bodyMedium = TextStyle(fontSize = (13.5f * f).sp, lineHeight = (19f * f).sp),
        labelMedium = TextStyle(fontSize = (11.5f * f).sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    )
    CompositionLocalProvider(
        LocalPalette provides p,
        LocalBackdropMedia provides media,
        LocalGlassStyle provides glassStyle,
    ) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}

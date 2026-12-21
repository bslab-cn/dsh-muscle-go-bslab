package com.bslab.dshmuscle.data

import android.content.Context
import android.net.Uri
import androidx.compose.ui.graphics.Color
import com.bslab.dshmuscle.ui.Palette
import com.bslab.dshmuscle.ui.ThemePreset
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Local storage and parser for DSH Go schema-1 ThemePack archives (.zip).
 * Supports theme.json palettes plus light/dark static, animated (WebP/GIF/PNG),
 * and seamless looping MP4 video backdrops.
 */
data class CustomThemePack(
    val id: String,
    val name: String,
    val light: Palette,
    val dark: Palette,
    val backdropLight: File?,
    val backdropDark: File?,
    val backdropOpacityLight: Float,
    val backdropOpacityDark: Float,
    val isGlass: Boolean,
)

class ThemePackStore(private val context: Context) {
    private val rootDir: File get() = File(context.filesDir, "themes").apply { mkdirs() }

    fun list(): List<CustomThemePack> =
        rootDir.listFiles()?.filter { it.isDirectory }?.mapNotNull(::loadFolder)?.sortedBy { it.name }.orEmpty()

    fun delete(id: String) {
        val safe = sanitizeId(id) ?: return
        File(rootDir, safe).deleteRecursively()
    }

    /** Imports a DSH Go schema-1 .zip archive from a content URI. */
    fun importZip(uri: Uri): CustomThemePack {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取所选文件")
        return input.use { importZipStream(it) }
    }

    /** Imports a DSH Go schema-1 .zip archive from a local cached file. */
    fun importZipFile(file: File): CustomThemePack =
        file.inputStream().use { importZipStream(it) }

    private fun importZipStream(input: java.io.InputStream): CustomThemePack {
        val tempDir = File(context.cacheDir, "theme-import-${System.nanoTime()}").apply { mkdirs() }
        try {
            var totalBytes = 0L
            var entryCount = 0
            ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val rawEntryName = entry.name.replace('\\', '/')
                        val isMacJunk = rawEntryName.startsWith("__MACOSX/") || "/__MACOSX/" in rawEntryName
                        if (!entry.isDirectory && !isMacJunk) {
                            val name = rawEntryName.substringAfterLast('/')
                            if (name.isNotBlank() && !name.startsWith(".") && !name.contains("..")) {
                                entryCount++
                                if (entryCount > 64) {
                                    throw IllegalStateException("主题包文件数量过多（超过 64 个）")
                                }
                                val lower = name.lowercase()
                                val allowed = lower == "theme.json" ||
                                    lower.endsWith(".webp") ||
                                    lower.endsWith(".png") ||
                                    lower.endsWith(".gif") ||
                                    lower.endsWith(".jpg") ||
                                    lower.endsWith(".jpeg") ||
                                    lower.endsWith(".mp4")
                                if (allowed) {
                                    val out = File(tempDir, name)
                                    FileOutputStream(out).use { fos ->
                                        val buf = ByteArray(16 * 1024)
                                        while (true) {
                                            val n = zis.read(buf)
                                            if (n <= 0) break
                                            totalBytes += n
                                            if (totalBytes > 60 * 1024 * 1024) {
                                                throw IllegalStateException("主题包超过 60 MB 限制")
                                            }
                                            fos.write(buf, 0, n)
                                        }
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }

            val manifestFile = File(tempDir, "theme.json")
            if (!manifestFile.exists()) throw IllegalStateException("压缩包中缺少 theme.json")
            val json = JSONObject(manifestFile.readText())
            val rawId = json.optString("id").ifBlank { "theme-${System.currentTimeMillis()}" }
            val safeId = sanitizeId(rawId) ?: "theme-${System.currentTimeMillis()}"
            val dest = File(rootDir, safeId)
            if (dest.exists()) dest.deleteRecursively()
            dest.mkdirs()
            tempDir.listFiles()?.forEach { f -> f.copyTo(File(dest, f.name), overwrite = true) }
            return loadFolder(dest) ?: throw IllegalStateException("主题包格式解析失败")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun loadFolder(dir: File): CustomThemePack? = runCatching {
        val manifestFile = File(dir, "theme.json")
        if (!manifestFile.exists()) return null
        val json = JSONObject(manifestFile.readText())
        val id = dir.name
        val titleObj = json.optJSONObject("title")
        val name = titleObj?.optString("zh")?.takeIf { it.isNotBlank() }
            ?: json.optString("name").takeIf { it.isNotBlank() }
            ?: titleObj?.optString("en")?.takeIf { it.isNotBlank() }
            ?: id

        val pal = json.optJSONObject("palette")
        val seedLight = parseHex(pal?.optString("seed")) ?: ThemePreset.Amber.light.accent
        val seedDark = parseHex(pal?.optString("seedDark")) ?: seedLight

        val lightObj = pal?.optJSONObject("light")
        val darkObj = pal?.optJSONObject("dark")

        val baseLight = ThemePreset.Paper.light
        val baseDark = ThemePreset.Paper.dark

        val lightBg = parseHex(lightObj?.optString("backdropTop")) ?: baseLight.ink
        val lightCard = parseHex(lightObj?.optString("surface")) ?: baseLight.card
        val lightAccent = parseHex(lightObj?.optString("rule")) ?: seedLight
        val lightText = parseHex(lightObj?.optString("onSurface")) ?: baseLight.text
        val lightMuted = parseHex(lightObj?.optString("onSurfaceVariant")) ?: baseLight.muted
        val lightBubble = parseHex(lightObj?.optString("userBubble")) ?: lightAccent

        val darkBg = parseHex(darkObj?.optString("backdropTop")) ?: baseDark.ink
        val darkCard = parseHex(darkObj?.optString("surface")) ?: baseDark.card
        val darkCardHigh = parseHex(darkObj?.optString("composerFill")) ?: darkCard.copy(alpha = 0.95f)
        val darkAccent = parseHex(darkObj?.optString("rule")) ?: seedDark
        val darkText = parseHex(darkObj?.optString("onSurface")) ?: baseDark.text
        val darkMuted = parseHex(darkObj?.optString("onSurfaceVariant")) ?: baseDark.muted
        val darkStroke = parseHex(darkObj?.optString("composerBorder"))?.copy(alpha = 0.55f) ?: baseDark.stroke
        val darkBubble = parseHex(darkObj?.optString("userBubble")) ?: darkAccent.copy(alpha = 0.25f)

        val light = baseLight.copy(
            ink = lightBg,
            glowA = lightAccent.copy(alpha = 0.20f),
            glowB = seedLight.copy(alpha = 0.14f),
            card = lightCard,
            cardHigh = parseHex(lightObj?.optString("backdropBottom")) ?: baseLight.cardHigh,
            text = lightText,
            muted = lightMuted,
            accent = lightAccent,
            userBubble = lightBubble,
            onUserBubble = if (lightBubble == lightAccent) Color.White else lightText,
        )

        val dark = baseDark.copy(
            ink = darkBg,
            glowA = darkAccent.copy(alpha = 0.22f),
            glowB = seedDark.copy(alpha = 0.14f),
            card = darkCard,
            cardHigh = darkCardHigh,
            stroke = darkStroke,
            text = darkText,
            muted = darkMuted,
            accent = darkAccent,
            userBubble = darkBubble,
            onUserBubble = darkText,
        )

        val surfaces = json.optJSONObject("surfaces")
        fun existingSurfaceFile(key: String): File? =
            surfaces?.optString(key)?.takeIf { it.isNotBlank() }
                ?.let { File(dir, it) }?.takeIf { it.exists() }

        val backdropLight = existingSurfaceFile("backdropVideo")
            ?: existingSurfaceFile("backdropImage")
        val backdropDark = existingSurfaceFile("backdropVideoDark")
            ?: existingSurfaceFile("backdropImageDark")
            ?: backdropLight
        val opacityLight = surfaces?.optDouble("backdropOpacity", 0.85)
            ?.takeIf { !it.isNaN() }?.toFloat()?.coerceIn(0.15f, 1.0f) ?: 0.85f
        val opacityDark = if (surfaces?.has("backdropOpacityDark") == true) {
            surfaces.optDouble("backdropOpacityDark", opacityLight.toDouble())
                .takeIf { !it.isNaN() }?.toFloat()?.coerceIn(0.15f, 1.0f) ?: opacityLight
        } else {
            opacityLight
        }
        val isGlass = surfaces?.optString("preset") == "glass" ||
            backdropLight != null || backdropDark != null

        CustomThemePack(
            id = id,
            name = name,
            light = light,
            dark = dark,
            backdropLight = backdropLight,
            backdropDark = backdropDark,
            backdropOpacityLight = opacityLight,
            backdropOpacityDark = opacityDark,
            isGlass = isGlass,
        )
    }.getOrNull()

    private fun parseHex(raw: String?): Color? {
        if (raw.isNullOrBlank()) return null
        val hex = raw.trim().removePrefix("#")
        val value = hex.toLongOrNull(16) ?: return null
        return when (hex.length) {
            6 -> Color((0xFF000000L or value).toInt())
            8 -> Color(value.toInt())
            else -> null
        }
    }

    private fun sanitizeId(raw: String): String? {
        val clean = raw.lowercase().replace(Regex("[^a-z0-9_-]"), "-").trim('-').take(40)
        return clean.takeIf { it.isNotBlank() }
    }
}

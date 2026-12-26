package com.bslab.dshmuscle.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.isSimple
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards against the Compose 1.7 + Skia `Path.op(INTERSECT)` touch hit-test cutoff at `y >= 8192px`:
 *
 * When `.clip(shape)` is applied with an asymmetric `RoundedCornerShape` (different corner radii),
 * `RoundRect.isSimple` is false, so `GraphicsLayerKt.setOutline` routes it through `setPathOutline`,
 * turning `GraphicsLayer.getOutline()` into `Outline.Generic(Path)`. `ShapeContainingUtil.isInPath`
 * then intersects the clip path with a 0.01px probe rect via Skia `Path.op`, which collapses to empty
 * at `y >= 8192f` (`ulp(8192f) = 2^-10`, so `0.01f` falls under Skia's ULP coincidence threshold).
 *
 * Tall containers (like `AssistantBubble`, `UserBubble`, `ChatImageBubble`) must therefore paint
 * asymmetric shapes via `.background(..., shape)` + `.border(..., shape)` instead of `.clip(shape)`.
 */
class BubbleClipHitTestGuardTest {

    @Test
    fun asymmetricRoundRectIsNotSimpleWhereasUniformIsSimple() {
        val asymmetric = RoundRect(
            left = 0f,
            top = 0f,
            right = 1190f,
            bottom = 15000f,
            topLeftCornerRadius = CornerRadius(21f, 21f),
            topRightCornerRadius = CornerRadius(70f, 70f),
            bottomRightCornerRadius = CornerRadius(70f, 70f),
            bottomLeftCornerRadius = CornerRadius(70f, 70f),
        )
        val uniform = RoundRect(
            left = 0f,
            top = 0f,
            right = 1190f,
            bottom = 15000f,
            cornerRadius = CornerRadius(70f, 70f),
        )
        assertFalse("Asymmetric RoundRect triggers Path outline in Compose 1.7", asymmetric.isSimple)
        assertTrue("Uniform RoundRect stays on fast RoundRect hit-test path", uniform.isSimple)
    }

    @Test
    fun noUiFileClipsWithAsymmetricRoundedCornerShape() {
        val uiDir = listOf(
            File("src/main/java/com/bslab/dshmuscle/ui"),
            File("app/src/main/java/com/bslab/dshmuscle/ui"),
        ).firstOrNull { it.isDirectory }
            ?: error("Cannot locate ui source directory from ${File(".").absolutePath}")

        val shapeDecl = Regex("""val\s+([A-Za-z0-9_]+)\s*=\s*RoundedCornerShape\(([^)]+)\)""")
        val inlineClip = Regex("""\.clip\(\s*RoundedCornerShape\(([^)]+)\)\s*\)""")
        val violations = mutableListOf<String>()

        val blockComment = Regex("""/\*[\s\S]*?\*/""")
        val lineComment = Regex("""//[^\n]*""")

        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText()
                    .replace(blockComment, "")
                    .replace(lineComment, "")
                val asymmetricNames = shapeDecl.findAll(text)
                    .filter { isAsymmetricCornerArgs(it.groupValues[2]) }
                    .map { it.groupValues[1] }
                    .toSet()

                for (name in asymmetricNames) {
                    val clipUse = Regex("""\.clip\(\s*$name\s*\)""")
                    if (clipUse.containsMatchIn(text)) {
                        violations += "${file.name}: .clip($name) uses asymmetric RoundedCornerShape"
                    }
                }
                inlineClip.findAll(text).forEach { m ->
                    if (isAsymmetricCornerArgs(m.groupValues[1])) {
                        violations += "${file.name}: ${m.value} uses asymmetric RoundedCornerShape"
                    }
                }
            }

        assertEquals(
            "Asymmetric RoundedCornerShape must not be passed to .clip(...) (causes y>=8192px touch dead zone)",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun parsesTallReplyVideoAndAngleBracketApkLinks() {
        val videoLine = "请审看上面的四栏对比图与 [同屏对比_四阶段演示_720p.mp4](file:///Users/demo/workspace/render/同屏对比_四阶段演示_720p.mp4)。接下来请确认推进方案："
        val parsedVideo = MarkdownInlineParser.parseLine(videoLine)
        val videoLinks = parsedVideo.tokens.filterIsInstance<InlineSpanToken.Link>()
        assertEquals(1, videoLinks.size)
        assertEquals(
            InlineLinkKind.File("/Users/demo/workspace/render/同屏对比_四阶段演示_720p.mp4"),
            videoLinks[0].link,
        )

        val apkLine = "- **安装包归档**：[dsh-muscle-go-bslab.apk](</Users/demo/workspace/dist/dsh-muscle-go-bslab.apk>)"
        val parsedApk = MarkdownInlineParser.parseLine(apkLine)
        val apkLinks = parsedApk.tokens.filterIsInstance<InlineSpanToken.Link>()
        assertEquals(1, apkLinks.size)
        assertEquals(
            InlineLinkKind.File("/Users/demo/workspace/dist/dsh-muscle-go-bslab.apk"),
            apkLinks[0].link,
        )
    }

    private fun isAsymmetricCornerArgs(rawArgs: String): Boolean {
        val parts = rawArgs.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size <= 1) return false
        val values = parts.map { it.substringAfter('=').trim() }
        return values.toSet().size > 1
    }
}

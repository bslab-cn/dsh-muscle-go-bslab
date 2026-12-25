package com.bslab.dshmuscle.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

enum class WindowWidthTier {
    Compact,
    Medium,
    Expanded,
}

data class WindowLayoutSpec(
    val tier: WindowWidthTier,
    val widthDp: Int,
    val heightDp: Int,
    val isTablet: Boolean,
    val usePersistentSidebar: Boolean,
    val sidebarWidthDp: Int,
    val drawerMaxWidthDp: Int?,
    val contentMaxWidthDp: Int?,
    val chatMaxWidthDp: Int?,
    val userBubbleMaxWidthDp: Int,
    val sheetMaxWidthDp: Int?,
    val isCompactHeight: Boolean,
)

fun computeWindowLayout(widthDp: Int, heightDp: Int): WindowLayoutSpec = when {
    widthDp < 600 -> WindowLayoutSpec(
        tier = WindowWidthTier.Compact,
        widthDp = widthDp,
        heightDp = heightDp,
        isTablet = false,
        usePersistentSidebar = false,
        sidebarWidthDp = 0,
        drawerMaxWidthDp = null,
        contentMaxWidthDp = null,
        chatMaxWidthDp = null,
        userBubbleMaxWidthDp = 320,
        sheetMaxWidthDp = null,
        isCompactHeight = heightDp < 500,
    )
    widthDp in 600..839 -> WindowLayoutSpec(
        tier = WindowWidthTier.Medium,
        widthDp = widthDp,
        heightDp = heightDp,
        isTablet = true,
        usePersistentSidebar = false,
        sidebarWidthDp = 0,
        drawerMaxWidthDp = 340,
        contentMaxWidthDp = 580,
        chatMaxWidthDp = 620,
        userBubbleMaxWidthDp = 440,
        sheetMaxWidthDp = 560,
        isCompactHeight = heightDp < 540,
    )
    else -> WindowLayoutSpec(
        tier = WindowWidthTier.Expanded,
        widthDp = widthDp,
        heightDp = heightDp,
        isTablet = true,
        usePersistentSidebar = true,
        sidebarWidthDp = 336,
        drawerMaxWidthDp = 340,
        contentMaxWidthDp = 680,
        chatMaxWidthDp = 760,
        userBubbleMaxWidthDp = 480,
        sheetMaxWidthDp = 600,
        isCompactHeight = heightDp < 540,
    )
}

val LocalWindowLayout = compositionLocalOf { computeWindowLayout(390, 844) }

@Composable
fun ProvideWindowLayout(content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val spec = computeWindowLayout(
            widthDp = maxWidth.value.toInt(),
            heightDp = maxHeight.value.toInt(),
        )
        CompositionLocalProvider(LocalWindowLayout provides spec) {
            content()
        }
    }
}

fun Modifier.constrainMaxWidth(maxWidthDp: Int?): Modifier =
    if (maxWidthDp != null) this.widthIn(max = maxWidthDp.dp) else this

@Composable
fun CenteredMaxWidth(
    maxWidthDp: Int?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    if (maxWidthDp == null) {
        Box(modifier.fillMaxWidth()) { content() }
    } else {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = maxWidthDp.dp).fillMaxWidth()) {
                content()
            }
        }
    }
}

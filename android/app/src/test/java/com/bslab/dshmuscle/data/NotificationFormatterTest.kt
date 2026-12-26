package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationFormatterTest {
    @Test
    fun cleansMarkdownMarkersAndLinks() {
        val raw = "### 已完成\n1. **「新建会话」** 见 [WorkspaceSheets.kt](file:///tmp/a.kt) 与 `AppViewModel.kt`"
        assertEquals(
            "已完成 1. 「新建会话」 见 WorkspaceSheets.kt 与 AppViewModel.kt",
            NotificationFormatter.cleanMarkdown(raw, maxChars = 160),
        )
    }

    @Test
    fun splitsPrefixTagIntoSubText() {
        val (title, tag) = NotificationFormatter.splitTitleAndTag(
            rawTitle = "回复完成 · 核对版本差异与升级方案",
            fallbackTitle = "新回复",
            defaultTag = "回复完成",
        )
        assertEquals("核对版本差异与升级方案", title)
        assertEquals("回复完成", tag)
    }

    @Test
    fun keepsPlainTitleWithDefaultTag() {
        val (title, tag) = NotificationFormatter.splitTitleAndTag(
            rawTitle = "联调微信控机",
            fallbackTitle = "新回复",
            defaultTag = "回复完成",
        )
        assertEquals("联调微信控机", title)
        assertEquals("回复完成", tag)
    }
}

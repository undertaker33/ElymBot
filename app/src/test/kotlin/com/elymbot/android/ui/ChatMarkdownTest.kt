package com.elymbot.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownTest {
    private fun render(text: String) = renderChatMarkdown(text, Color.Black, Color.Blue)

    @Test
    fun chinesePunctuationAndHeadingsKeepEmphasis() {
        assertEquals("请注意。", render("请***注意***。").text)
        val body = render("# 标题\n\n请**“确认”**后再**继续**。")
        assertEquals("标题\n\n请“确认”后再继续。", body.text)
        val bold = body.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }
        assertEquals(listOf("标题", "“确认”", "继续"), bold.map { body.text.substring(it.start, it.end) })
    }

    @Test
    fun codeAndEscapesStayLiteral() {
        val body = render("\\*\\*原文\\*\\* `**测试**`\n\n```kt\n前**“代码”**后\n```")
        assertEquals("**原文** **测试**\n\n前**“代码”**后", body.text)
        assertEquals(2, body.spanStyles.count { it.item.fontFamily == FontFamily.Monospace })
    }

    @Test
    fun listsQuotesAndRemoteMediaProduceSelectableText() {
        val body = render("> 引用\n\n3. 甲\n4. 乙\n\n- [链接](https://example.org)\n- ![图片](https://example.org/image)")
        assertEquals("┃ 引用\n\n3. 甲\n4. 乙\n\n• 链接 (https://example.org)\n• 图片", body.text)
        assertTrue(body.getLinkAnnotations(0, body.length).isEmpty())
    }

    @Test
    fun unfinishedMessagesAndDeepNestingRemainReadable() {
        assertEquals("等待**回复", render("等待**回复").text)
        val nested = "> ".repeat(80) + "正文"
        assertEquals(nested, render(nested).text)
    }
}

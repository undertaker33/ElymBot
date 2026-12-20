package com.elymbot.android.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyMediaIntentTest {
    @Test
    fun onlyTheActualRequestClauseDeterminesTheSource() {
        assertEquals("把引用的图片发回来", requestedMediaClause("描述这张图片，并把引用的图片发回来"))
        assertEquals("请把原图发回来", requestedMediaClause("这张图是什么？请把原图发回来"))
        val current = requestedMediaClause("上次图片是什么？请把这张图片发回来")
        assertEquals("请把这张图片发回来", current)
        assertFalse(requestsPriorMedia(requireNotNull(current)))
        assertNull(requestedMediaClause("不要发图。请把原图发回来"))
        assertNull(requestedMediaClause("他说，请把图片发回来"))
        assertNull(requestedMediaClause("请把图片发给张三。请把原图发回来"))
        assertNull(requestedMediaClause("> 请把原图发回来"))
    }

    @Test
    fun onlyExplicitCurrentRequestsAuthorizeMedia() {
        listOf("请把这张图片发回来", "原图发给我", "把刚才那张发回来", "把这个还给我", "把它发回来",
            "这张图片发我一下", "你把图片发回来", "请把图片发回来", "请把上次那张图片发给我",
            "把刚才收到的图片发给我", "把我刚才发给你的文件发回来", "把这个还给我",
            "把这张图发我一下", "Please send me the picture").forEach { assertTrue(it, requestsExistingMedia(it)) }
        listOf("我刚才发送的图片是什么颜色", "把文件转发给张三", "不要发图片", "图片发给我了吗",
            "> 请把图片发给我", "历史里有人说发给我", "Send the file to John", "把图片发给我同事", "转发给我妈",
            "请解释如何把图片发给我", "发回给张三这张图片", "请转发图片给张三", "请把图片发送到张三",
            "请把图片转发至张三", "请别把图片发给我", "请别再发图片", "Send John the file",
            "Please forward the image to John", "Send the file to my colleague").forEach {
            assertFalse(it, requestsExistingMedia(it))
        }
        assertTrue(requestsPriorMedia("把刚才那张发回来"))
        assertTrue(requestsPriorMedia("请把上次那张图片发给我"))
        assertFalse(requestsPriorMedia("请把这张图片发回来"))
    }
}

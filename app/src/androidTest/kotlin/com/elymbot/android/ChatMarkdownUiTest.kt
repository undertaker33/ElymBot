package com.elymbot.android

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.MessageBubble
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMarkdownUiTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun longPressCopiesOriginalMarkdownFromRenderedBubble() {
        val source = "请**“确认”**后再**继续**。"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        val closed = AtomicBoolean()
        // Exercise the real selection menu actions independently of OEM toolbar layout.
        val toolbar = object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                val copy = dataProvider.data().components.filterIsInstance<TextContextMenuItem>()
                    .single { it.label == context.getString(R.string.elym_chat_copy_original) }
                copy.onClick(object : TextContextMenuSession {
                    override fun close() {
                        closed.set(true)
                    }
                })
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                MessageBubble(ChatMessage("test", source), persona = "", onRetryDelivery = null)
                            }
                        }
                    }
                }
            }
            val body = compose.onNodeWithText("请“确认”后再继续。", useUnmergedTree = true)
            val text = body.fetchSemanticsNode().config[SemanticsProperties.Text].single()
            assertTrue(text.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
            try {
                body.performTouchInput { longClick() }
                compose.waitUntil(5_000) { closed.get() }
                assertEquals(source, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            } finally {
                if (closed.get() && Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
            }
        }
    }

    @Test
    fun longPressCopiesOnlySelectedRenderedMarkdownWord() {
        val source = "one **bold** two"
        val expected = "bold"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clearClipboard(clipboard)
        val copyLabels = setOf("Copy", "复制")
        val copied = AtomicBoolean()
        val toolbar = object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                val copy = dataProvider.data().components.filterIsInstance<TextContextMenuItem>()
                    .single { it.label in copyLabels }
                copy.onClick(object : TextContextMenuSession {
                    override fun close() {
                        copied.set(true)
                    }
                })
            }
        }

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ElymBotTheme(dark = false, reducedMotion = true) {
                            CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    MessageBubble(ChatMessage("test", source), persona = "", onRetryDelivery = null)
                                }
                            }
                        }
                    }
                }
                val body = compose.onNodeWithText("one bold two", useUnmergedTree = true)
                val rendered = body.fetchSemanticsNode().config[SemanticsProperties.Text].single()
                assertTrue(
                    rendered.spanStyles.any { style ->
                        style.item.fontWeight == FontWeight.Bold &&
                            rendered.text.substring(style.start, style.end) == expected
                    },
                )

                body.performTouchInput { longClick() }
                compose.waitUntil(5_000) { copied.get() }
                val clip = clipboard.primaryClip
                assertEquals(1, clip?.itemCount)
                assertEquals(expected, clip?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.text?.toString())
            }
        } finally {
            clearClipboard(clipboard)
        }
    }
}

private fun clearClipboard(clipboard: ClipboardManager) {
    if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
    else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
}

package com.elymbot.android

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.ChatDisplayPart
import com.elymbot.android.ui.ChatMediaKind
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatMessageReference
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.ExternalConversationKind
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformActionConfirmation
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMediaDisplayUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun oversizedAttachmentsShowLimitsWithoutRenderingThumbnails() {
        val tempDir = createTempTestDir()
        try {
            val uri = writeTestPng(tempDir, "oversized.png", Color.rgb(150, 110, 95))
            val image = ChatDisplayPart.Attachment(uri, ChatMediaKind.IMAGE, name = "oversized.png", tooLarge = true)
            val file = ChatDisplayPart.Attachment(uri, ChatMediaKind.FILE, name = "report.pdf", tooLarge = true)
            val messages = listOf(ChatMessage(
                id = "oversized", parts = listOf(image, file),
                reference = ChatMessageReference(messageId = "quoted", parts = listOf(image, file)),
            ))
            mountChatPage(MutableStateFlow(Conversation(messages = messages)), main = true)
            val imageLimit = compose.activity.getString(R.string.elym_media_too_large, label(R.string.elym_media_image))
            val fileLimit = compose.activity.getString(R.string.elym_media_too_large, label(R.string.elym_media_file))
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(imageLimit, substring = true).fetchSemanticsNodes().size == 2
            }
            compose.onAllNodesWithText(fileLimit, substring = true).assertCountEquals(2)
            compose.onAllNodesWithText("oversized.png", substring = true).assertCountEquals(2)
            compose.onAllNodesWithText("report.pdf", substring = true).assertCountEquals(2)
            compose.onAllNodesWithContentDescription(label(R.string.elym_attachment)).assertCountEquals(0)
            compose.onAllNodesWithContentDescription(label(R.string.elym_media_reference_image)).assertCountEquals(0)
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mainSessionRendersOrderedTextMultiImageMediaUnavailableAndUnsupportedSafely() {
        val tempDir = createTempTestDir()
        try {
            val firstImageUri = writeTestPng(tempDir, "first.png", Color.rgb(190, 120, 90))
            val secondImageUri = writeTestPng(tempDir, "second.png", Color.rgb(90, 140, 120))
            val brokenImageUri = Uri.fromFile(File(tempDir, "missing.png"))
            val dummyMediaUri = Uri.fromFile(File(tempDir, "sample.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) })

            val mixedTextImageMessage = ChatMessage(
                id = "m-mixed",
                text = "第一段 第二段",
                image = firstImageUri,
                parts = listOf(
                    ChatDisplayPart.Text("第一段"),
                    ChatDisplayPart.Attachment(firstImageUri, ChatMediaKind.IMAGE),
                    ChatDisplayPart.Text("第二段"),
                    ChatDisplayPart.Attachment(secondImageUri, ChatMediaKind.IMAGE),
                ),
            )
            val mediaCardsMessage = ChatMessage(
                id = "m-media",
                assistant = true,
                parts = listOf(
                    ChatDisplayPart.Attachment(dummyMediaUri, ChatMediaKind.VOICE),
                    ChatDisplayPart.Attachment(dummyMediaUri, ChatMediaKind.AUDIO, name = "meeting-audio.mp3"),
                    ChatDisplayPart.Attachment(dummyMediaUri, ChatMediaKind.VIDEO, name = "demo-clip.mp4"),
                    ChatDisplayPart.Attachment(dummyMediaUri, ChatMediaKind.FILE, name = "https://example.com/report.pdf"),
                ),
            )
            val unavailableAndUnsupportedMessage = ChatMessage(
                id = "m-fallback",
                parts = listOf(
                    ChatDisplayPart.Attachment(brokenImageUri, ChatMediaKind.IMAGE),
                    ChatDisplayPart.Attachment(
                        uri = null,
                        kind = ChatMediaKind.FILE,
                        name = "/data/user/0/com.elymbot.android/files/private_secret.pdf",
                    ),
                    ChatDisplayPart.Unsupported("poll"),
                ),
            )

            val conversationFlow = MutableStateFlow(
                Conversation(
                    messages = listOf(
                        mixedTextImageMessage,
                        mediaCardsMessage,
                        unavailableAndUnsupportedMessage,
                    ),
                ),
            )
            mountChatPage(conversationFlow = conversationFlow, main = true)

            val attachmentLabel = label(R.string.elym_attachment)
            val voiceLabel = label(R.string.elym_media_voice)
            val audioLabel = label(R.string.elym_media_audio)
            val videoLabel = label(R.string.elym_media_video)
            val fileLabel = label(R.string.elym_media_file)
            val imageUnavailableLabel = label(R.string.elym_media_image_unavailable)
            val fileUnavailableLabel = label(R.string.elym_media_file_unavailable)
            val unsupportedPollLabel = compose.activity.getString(R.string.elym_media_unsupported_kind, "poll")

            // Verify unavailable & unsupported message at bottom first, and confirm private paths never leak.
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(unsupportedPollLabel))
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(imageUnavailableLabel).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(imageUnavailableLabel).assertIsDisplayed()
            compose.onNodeWithText(fileUnavailableLabel).assertIsDisplayed()
            compose.onNodeWithText(unsupportedPollLabel).assertIsDisplayed()
            compose.onAllNodesWithText("/data/user/0", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("private_secret.pdf", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText(tempDir.absolutePath, substring = true).assertCountEquals(0)

            // Verify voice, audio, video, and file cards are distinct, read-only, and URL-like name is non-clickable plain text.
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("https://example.com/report.pdf"))
            compose.onNodeWithText(voiceLabel).assertIsDisplayed()
            compose.onNodeWithText(audioLabel).assertIsDisplayed()
            compose.onNodeWithText("meeting-audio.mp3").assertIsDisplayed()
            compose.onNodeWithText(videoLabel).assertIsDisplayed()
            compose.onNodeWithText("demo-clip.mp4").assertIsDisplayed()
            compose.onNodeWithText(fileLabel).assertIsDisplayed()
            compose.onNodeWithText("https://example.com/report.pdf").assertIsDisplayed()

            compose.onAllNodes(hasText(voiceLabel) and hasClickAction()).assertCountEquals(0)
            compose.onAllNodes(hasText("demo-clip.mp4") and hasClickAction()).assertCountEquals(0)
            compose.onAllNodes(hasText("https://example.com/report.pdf") and hasClickAction()).assertCountEquals(0)

            // Verify interleaved text and two images render in exact order without duplicating legacy text/image.
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("第一段"))
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(attachmentLabel).fetchSemanticsNodes().size == 2
            }
            compose.onAllNodesWithText("第一段 第二段").assertCountEquals(0)
            val text1Top = compose.onNodeWithText("第一段").fetchSemanticsNode().boundsInRoot.top
            val text2Top = compose.onNodeWithText("第二段").fetchSemanticsNode().boundsInRoot.top
            val imageTops = compose.onAllNodesWithContentDescription(attachmentLabel)
                .fetchSemanticsNodes()
                .map { it.boundsInRoot.top }
                .sorted()
            assertEquals(2, imageTops.size)
            assertTrue("Expected first text above first image", text1Top < imageTops[0])
            assertTrue("Expected first image above second text", imageTops[0] < text2Top)
            assertTrue("Expected second text above second image", text2Top < imageTops[1])
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mainAndReadOnlyPlatformSessionsRenderSeparatedReferencesAndUnavailableFallback() {
        val tempDir = createTempTestDir()
        try {
            val thumbUri = writeTestPng(tempDir, "thumb.png", Color.rgb(130, 110, 160))
            val brokenThumbUri = Uri.fromFile(File(tempDir, "missing-thumb.png"))
            val fileUri = Uri.fromFile(File(tempDir, "attach.bin").apply { writeBytes(byteArrayOf(7)) })

            val messages = listOf(
                ChatMessage(
                    id = "m-ref-rich",
                    author = "外部成员",
                    text = "当前回复正文",
                    parts = listOf(ChatDisplayPart.Text("当前回复正文")),
                    reference = ChatMessageReference(
                        messageId = "ref-rich-id",
                        author = "林深",
                        text = "原消息摘要",
                        parts = listOf(
                            ChatDisplayPart.Text("原消息摘要"),
                            ChatDisplayPart.Attachment(thumbUri, ChatMediaKind.IMAGE),
                            ChatDisplayPart.Attachment(fileUri, ChatMediaKind.FILE, name = "方案.docx"),
                            ChatDisplayPart.Text("引用后续文字"),
                        ),
                    ),
                ),
                ChatMessage(
                    id = "m-ref-empty",
                    assistant = true,
                    text = "针对失效引用的回答",
                    reference = ChatMessageReference(messageId = "opaque-missing-ref-id"),
                ),
                ChatMessage(
                    id = "m-ref-broken-image",
                    text = "图已失效",
                    reference = ChatMessageReference(
                        messageId = "ref-broken-img",
                        author = "同行",
                        parts = listOf(ChatDisplayPart.Attachment(brokenThumbUri, ChatMediaKind.IMAGE)),
                    ),
                ),
            )

            val refLabel = label(R.string.elym_media_reference_label)
            val refThumbDesc = label(R.string.elym_media_reference_image)
            val refUnavailable = label(R.string.elym_media_reference_unavailable)
            val imageUnavailable = label(R.string.elym_media_image_unavailable)
            val expectedFileTag = compose.activity.getString(
                R.string.elym_media_named_summary,
                label(R.string.elym_media_file),
                "方案.docx",
            )

            // 1. Formal main session
            mountChatPage(
                conversationFlow = MutableStateFlow(Conversation(messages = messages, readOnly = false)),
                main = true,
            )
            assertReferenceMessages(
                refLabel = refLabel,
                refThumbDesc = refThumbDesc,
                refUnavailable = refUnavailable,
                imageUnavailable = imageUnavailable,
                expectedFileTag = expectedFileTag,
            )

            // 2. Read-only platform session
            mountChatPage(
                conversationFlow = MutableStateFlow(
                    Conversation(
                        messages = messages,
                        readOnly = true,
                        platformChannelId = "qq",
                        externalConversationId = "group:100",
                        externalConversationKind = ExternalConversationKind.GROUP,
                    ),
                ),
                main = false,
            )
            compose.onNodeWithText(label(R.string.elym_qq_read_only)).assertIsDisplayed()
            assertReferenceMessages(
                refLabel = refLabel,
                refThumbDesc = refThumbDesc,
                refUnavailable = refUnavailable,
                imageUnavailable = imageUnavailable,
                expectedFileTag = expectedFileTag,
            )
            compose.onAllNodesWithText(label(R.string.mr_reply)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.qq_reply_hosting)).assertCountEquals(0)
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun legacyImageAndTextMessagesRemainCompatibleWithoutDuplicateRendering() {
        val tempDir = createTempTestDir()
        try {
            val legacyImageUri = writeTestPng(tempDir, "legacy.png", Color.rgb(160, 130, 95))
            val messages = listOf(
                ChatMessage(id = "m-plain-legacy", text = "纯文本旧消息"),
                ChatMessage(id = "m-img-legacy", text = "旧图文消息", image = legacyImageUri),
                ChatMessage(
                    id = "m-dedup-new",
                    text = "去重新图文",
                    image = legacyImageUri,
                    parts = listOf(
                        ChatDisplayPart.Text("去重新图文"),
                        ChatDisplayPart.Attachment(legacyImageUri, ChatMediaKind.IMAGE),
                    ),
                ),
            )

            mountChatPage(
                conversationFlow = MutableStateFlow(Conversation(messages = messages)),
                main = true,
            )

            val attachmentLabel = label(R.string.elym_attachment)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(attachmentLabel).fetchSemanticsNodes().size == 2
            }

            compose.onNodeWithText("纯文本旧消息").assertIsDisplayed()
            compose.onNodeWithText("旧图文消息").assertIsDisplayed()
            compose.onAllNodesWithText("去重新图文").assertCountEquals(1)
            compose.onAllNodesWithContentDescription(attachmentLabel).assertCountEquals(2)
            compose.onAllNodesWithText(label(R.string.elym_media_reference_label)).assertCountEquals(0)

            val legacyTextTop = compose.onNodeWithText("旧图文消息").fetchSemanticsNode().boundsInRoot.top
            val dedupTextTop = compose.onNodeWithText("去重新图文").fetchSemanticsNode().boundsInRoot.top
            val imageTops = compose.onAllNodesWithContentDescription(attachmentLabel)
                .fetchSemanticsNodes()
                .map { it.boundsInRoot.top }
                .sorted()
            assertEquals(2, imageTops.size)
            assertTrue("Expected legacy image above legacy caption", imageTops[0] < legacyTextTop)
            assertTrue("Expected legacy message above newer dedup message", legacyTextTop < dedupTextTop)
            assertTrue("Expected dedup text above dedup image per parts order", dedupTextTop < imageTops[1])
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    private fun assertReferenceMessages(
        refLabel: String,
        refThumbDesc: String,
        refUnavailable: String,
        imageUnavailable: String,
        expectedFileTag: String,
    ) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("当前回复正文"))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(refThumbDesc).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("林深").assertIsDisplayed()
        compose.onAllNodesWithText("原消息摘要").assertCountEquals(1)
        compose.onNodeWithText("原消息摘要").assertIsDisplayed()
        compose.onNodeWithText(expectedFileTag).assertIsDisplayed()
        compose.onNodeWithContentDescription(refThumbDesc).assertIsDisplayed()
        compose.onNodeWithText("当前回复正文").assertIsDisplayed()

        // Reference preview is strictly separated above current message body and is non-clickable (no jump action).
        val summaryTop = compose.onNodeWithText("原消息摘要").getUnclippedBoundsInRoot().top
        val fileBounds = compose.onNodeWithText(expectedFileTag).getUnclippedBoundsInRoot()
        val nextBounds = compose.onNodeWithText("引用后续文字").getUnclippedBoundsInRoot()
        assertTrue("Expected quoted segments in order", nextBounds.top >= fileBounds.bottom ||
            (nextBounds.top < fileBounds.bottom && nextBounds.bottom > fileBounds.top && nextBounds.left >= fileBounds.right))
        val bodyTop = compose.onNodeWithText("当前回复正文").getUnclippedBoundsInRoot().top
        assertTrue("Expected reference summary above current message body", summaryTop < bodyTop)
        compose.onAllNodes(hasText("原消息摘要") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText(refLabel) and hasClickAction()).assertCountEquals(0)

        // Empty reference displays unavailable without leaking opaque messageId.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("针对失效引用的回答"))
        compose.onNodeWithText(refUnavailable).assertIsDisplayed()
        compose.onAllNodesWithText("opaque-missing-ref-id", substring = true).assertCountEquals(0)

        // Broken image inside reference degrades to unavailable image indicator.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("图已失效"))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(imageUnavailable).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("同行").assertIsDisplayed()
        compose.onNodeWithText(imageUnavailable).assertIsDisplayed()
    }

    private fun mountChatPage(
        conversationFlow: MutableStateFlow<Conversation>,
        main: Boolean,
    ) {
        val persona = PersonaCard(id = "persona-w19", name = "W19 Persona")
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val platformActionConfirmations = MutableStateFlow(emptyList<PlatformActionConfirmation>())
                override fun conversation(sessionId: String) = conversationFlow
                override fun sessions(personaId: String) = flowOf(emptyList<com.elymbot.android.ui.ConversationSummary>())
                override val commandNames = flowOf(emptyMap<ChatCommand, String>())
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
                override fun manualReplyTarget(sessionId: String, messageId: String) = flowOf(null)
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatPage(
                        model = model,
                        persona = persona,
                        id = if (main) "session-w19-main" else "session-w19-platform",
                        title = persona.name,
                        main = main,
                        personas = listOf(persona),
                        back = {},
                        current = true,
                        onSessions = {},
                        onEdit = {},
                        onDelete = {},
                        onRename = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun createTempTestDir(): File =
        File(compose.activity.cacheDir, "w19-ui-test-${UUID.randomUUID()}").apply { mkdirs() }

    private fun writeTestPng(dir: File, fileName: String, color: Int): Uri {
        val file = File(dir, fileName)
        val bitmap = Bitmap.createBitmap(48, 36, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            FileOutputStream(file).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }
        return Uri.fromFile(file)
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun unmount() {
        compose.activityRule.scenario.onActivity { activity -> activity.setContent {} }
        compose.waitForIdle()
    }
}

package com.elymbot.android

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.ChatDisplayPart
import com.elymbot.android.ui.ChatInputPart
import com.elymbot.android.ui.ChatMediaInputLimits
import com.elymbot.android.ui.ChatMediaInputRejection
import com.elymbot.android.ui.ChatMediaLimitException
import com.elymbot.android.ui.ChatMediaKind
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.ExternalConversationKind
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformActionConfirmation
import com.elymbot.android.ui.UiIssue
import com.elymbot.android.ui.UiServiceException
import com.elymbot.android.ui.WechatPluginId
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMediaInputUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private data class CapturedSendParts(
        val sessionId: String,
        val parts: List<ChatInputPart>,
        val replyToMessageId: String?,
    )

    private data class LaunchRecord(
        val requestCode: Int,
        val intent: Intent,
    )

    private class FakePickerRegistry(
        private val contextProvider: () -> Context,
    ) : ActivityResultRegistry() {
        val launches = CopyOnWriteArrayList<LaunchRecord>()
        var nextResultUris: List<Uri> = emptyList()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val intent = contract.createIntent(contextProvider(), input)
            launches += LaunchRecord(requestCode = requestCode, intent = intent)
            val uris = nextResultUris
            nextResultUris = emptyList()
            val resultIntent = when {
                uris.isEmpty() -> null
                uris.size == 1 -> Intent().setData(uris.single())
                else -> Intent().apply {
                    val clip = ClipData.newRawUri("picked", uris.first())
                    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                    clipData = clip
                }
            }
            val resultCode = if (uris.isEmpty()) Activity.RESULT_CANCELED else Activity.RESULT_OK
            dispatchResult(requestCode, resultCode, resultIntent)
        }
    }

    @Test
    fun actualLimitFailureKeepsTheDraft() {
        val tempDir = createTempTestDir()
        try {
            val image = writeTestPng(tempDir, "limit.png", Color.rgb(180, 120, 95))
            val session = "session-limit"
            val registry = FakePickerRegistry { compose.activity }
            mountChatPage(
                sessionIdState = mutableStateOf(session),
                conversations = mapOf(session to MutableStateFlow(Conversation())),
                registry = registry,
                onSendParts = { _, _, _ -> throw ChatMediaLimitException(ChatMediaInputRejection.SingleImageSizeExceeded) },
            )
            registry.nextResultUris = listOf(image)
            description(R.string.elym_composer_add).performClick()
            compose.onNodeWithText(label(R.string.elym_add_image)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("limit.png").fetchSemanticsNodes().isNotEmpty() }
            val input = description(R.string.elym_type_message)
            input.performTextInput("保留草稿")
            description(R.string.elym_send).performClick()
            val message = compose.activity.getString(R.string.chat_input_limit_single_image,
                (ChatMediaInputLimits.MaxSingleImageBytes / ChatMediaInputLimits.MiB).toInt())
            compose.waitUntil(5_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(label(R.string.elym_close)).performClick()
            assertEditableText(input, "保留草稿")
            compose.onNodeWithText("limit.png").assertIsDisplayed()
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun singleImageThenTextUsesOrderedParts() {
        val tempDir = createTempTestDir()
        try {
            val image = writeTestPng(tempDir, "single.png", Color.rgb(180, 120, 95))
            val session = "session-single-image"
            val parts = CopyOnWriteArrayList<CapturedSendParts>()
            val legacy = CopyOnWriteArrayList<String>()
            val registry = FakePickerRegistry { compose.activity }
            mountChatPage(
                sessionIdState = mutableStateOf(session),
                conversations = mapOf(session to MutableStateFlow(Conversation())),
                registry = registry,
                onSendParts = { id, items, reply -> parts += CapturedSendParts(id, items, reply) },
                onLegacySend = { legacy += it },
            )
            registry.nextResultUris = listOf(image)
            description(R.string.elym_composer_add).performClick()
            compose.onNodeWithText(label(R.string.elym_add_image)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("single.png").fetchSemanticsNodes().isNotEmpty() }
            description(R.string.elym_type_message).performTextInput("图片后文字")
            description(R.string.elym_send).performClick()
            compose.waitUntil(5_000) { parts.isNotEmpty() }
            assertTrue(legacy.isEmpty())
            assertEquals(listOf(ChatInputPart.Attachment(image, ChatMediaKind.IMAGE), ChatInputPart.Text("图片后文字")), parts.single().parts)
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun interleavedMultiMediaSelectionRemovalAndOrderedSubmission() {
        val tempDir = createTempTestDir()
        try {
            val img1 = writeTestPng(tempDir, "first.png", Color.rgb(180, 120, 95))
            val img2 = writeTestPng(tempDir, "second.png", Color.rgb(95, 145, 120))
            val audio = writeDummyFile(tempDir, "clip.mp3", 2048L)
            val video = writeDummyFile(tempDir, "demo.mp4", 4096L)
            val doc = writeDummyFile(tempDir, "report.pdf", 1024L)

            val sessionId = "session-w19-input"
            val conversationFlow = MutableStateFlow(Conversation())
            val capturedParts = CopyOnWriteArrayList<CapturedSendParts>()
            val registry = FakePickerRegistry { compose.activity }

            mountChatPage(
                sessionIdState = mutableStateOf(sessionId),
                conversations = mapOf(sessionId to conversationFlow),
                registry = registry,
                onSendParts = { id, parts, replyTo ->
                    capturedParts += CapturedSendParts(id, parts, replyTo)
                    conversationFlow.value = conversationFlow.value.copy(
                        messages = conversationFlow.value.messages + ChatMessage(
                            id = "u-multi-${capturedParts.size}",
                            assistant = false,
                            parts = parts.map { part ->
                                when (part) {
                                    is ChatInputPart.Text -> ChatDisplayPart.Text(part.text)
                                    is ChatInputPart.Attachment -> ChatDisplayPart.Attachment(part.uri, part.kind)
                                }
                            },
                        ),
                    )
                },
            )

            val input = description(R.string.elym_type_message)
            val add = description(R.string.elym_composer_add)
            val send = description(R.string.elym_send)

            // Type first text segment and pick two images in one multi-select action.
            input.performTextInput("第一段")
            registry.nextResultUris = listOf(img1, img2)
            add.performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_add_image)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.chat_input_add_audio)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.chat_input_add_video)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.chat_input_add_file)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_composer_commands)).assertIsDisplayed()
            compose.onAllNodesWithText(label(R.string.elym_media_voice)).assertCountEquals(0)

            compose.onNodeWithText(label(R.string.elym_add_image)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("second.png").fetchSemanticsNodes().isNotEmpty()
            }
            assertEditableText(input, "")
            val previewStrip = compose.onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange),
            )
            previewStrip.performScrollToNode(hasText("第一段"))
            compose.onNodeWithText("第一段").assertIsDisplayed()
            previewStrip.performScrollToNode(hasText("first.png"))
            compose.onNodeWithText("first.png").assertIsDisplayed()
            previewStrip.performScrollToNode(hasText("second.png"))
            compose.onNodeWithText("second.png").assertIsDisplayed()

            val imageIntent = registry.launches[0].intent
            assertTrue(
                imageIntent.action in setOf(
                    MediaStore.ACTION_PICK_IMAGES,
                    "androidx.activity.result.contract.action.PICK_IMAGES",
                    "com.google.android.gms.provider.action.PICK_IMAGES",
                    Intent.ACTION_OPEN_DOCUMENT,
                ),
            )

            // Type second text segment and pick existing audio, video, and document.
            input.performTextInput("第二段")
            registry.nextResultUris = listOf(audio)
            add.performClick()
            compose.onNodeWithText(label(R.string.chat_input_add_audio)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("clip.mp3").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, registry.launches[1].intent.action)
            assertTrue(registry.launches[1].intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
            assertEquals(
                listOf("audio/*"),
                registry.launches[1].intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList(),
            )

            registry.nextResultUris = listOf(video)
            add.performClick()
            compose.onNodeWithText(label(R.string.chat_input_add_video)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("demo.mp4").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(
                listOf("video/*"),
                registry.launches[2].intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList(),
            )

            registry.nextResultUris = listOf(doc)
            add.performClick()
            compose.onNodeWithText(label(R.string.chat_input_add_file)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("report.pdf").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(
                listOf("*/*"),
                registry.launches[3].intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList(),
            )

            // Remove second.png individually before submitting.
            val removeSecondLabel = compose.activity.getString(R.string.chat_input_remove_item, "second.png")
            previewStrip.performScrollToNode(hasContentDescription(removeSecondLabel))
            compose.onNodeWithContentDescription(removeSecondLabel).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("second.png").fetchSemanticsNodes().isEmpty()
            }

            // Type trailing text and submit; verify exact original order in sendParts.
            input.performTextInput("收尾")
            send.assertIsEnabled().performClick()
            compose.waitUntil(5_000) { capturedParts.size == 1 }
            compose.waitForIdle()

            assertEquals(
                CapturedSendParts(
                    sessionId = sessionId,
                    parts = listOf(
                        ChatInputPart.Text("第一段"),
                        ChatInputPart.Attachment(img1, ChatMediaKind.IMAGE),
                        ChatInputPart.Text("第二段"),
                        ChatInputPart.Attachment(audio, ChatMediaKind.AUDIO),
                        ChatInputPart.Attachment(video, ChatMediaKind.VIDEO),
                        ChatInputPart.Attachment(doc, ChatMediaKind.FILE),
                        ChatInputPart.Text("收尾"),
                    ),
                    replyToMessageId = null,
                ),
                capturedParts.single(),
            )
            assertEditableText(input, "")
            compose.onAllNodesWithText("report.pdf").assertCountEquals(0)
            compose.onNode(hasText("收尾") and !hasSetTextAction()).assertIsDisplayed()
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun removingTrailingAttachmentRollsBackTextAndOversizedImageShowsLimitFeedback() {
        val tempDir = createTempTestDir()
        try {
            val smallFile = writeDummyFile(tempDir, "notes.txt", 256L)
            val oversizedImage = writeDummyFile(
                tempDir,
                "huge.png",
                ChatMediaInputLimits.MaxSingleImageBytes + 16L,
            )

            val sessionId = "session-w19-limits"
            val conversationFlow = MutableStateFlow(Conversation())
            val registry = FakePickerRegistry { compose.activity }

            mountChatPage(
                sessionIdState = mutableStateOf(sessionId),
                conversations = mapOf(sessionId to conversationFlow),
                registry = registry,
            )

            val input = description(R.string.elym_type_message)
            val add = description(R.string.elym_composer_add)

            // Type text -> add file -> remove file -> text rolls back into input field.
            input.performTextInput("保留前文")
            registry.nextResultUris = listOf(smallFile)
            add.performClick()
            compose.onNodeWithText(label(R.string.chat_input_add_file)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("notes.txt").fetchSemanticsNodes().isNotEmpty()
            }
            assertEditableText(input, "")

            val removeFileLabel = compose.activity.getString(R.string.chat_input_remove_item, "notes.txt")
            compose.onNodeWithContentDescription(removeFileLabel).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("notes.txt").fetchSemanticsNodes().isEmpty()
            }
            assertEditableText(input, "保留前文")

            // Picking an oversized image (>12 MiB) displays clear localized feedback without losing typed text.
            registry.nextResultUris = listOf(oversizedImage)
            add.performClick()
            compose.onNodeWithText(label(R.string.elym_add_image)).performClick()
            val expectedMessage = compose.activity.getString(
                R.string.chat_input_limit_single_image,
                (ChatMediaInputLimits.MaxSingleImageBytes / ChatMediaInputLimits.MiB).toInt(),
            )
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(expectedMessage).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(expectedMessage).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_close)).performClick()
            compose.waitForIdle()
            assertEditableText(input, "保留前文")
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sessionSwitchRunningStateAndSendFailurePreserveDraftWithoutCrossSessionLeakage() {
        val tempDir = createTempTestDir()
        try {
            val fileA = writeDummyFile(tempDir, "doc-a.pdf", 512L)
            val sessionA = "session-w19-a"
            val sessionB = "session-w19-b"
            val sessionIdState = mutableStateOf(sessionA)
            val flowA = MutableStateFlow(Conversation())
            val flowB = MutableStateFlow(Conversation())
            val failSend = AtomicBoolean(true)
            val sendAttempts = CopyOnWriteArrayList<CapturedSendParts>()
            val registry = FakePickerRegistry { compose.activity }

            mountChatPage(
                sessionIdState = sessionIdState,
                conversations = mapOf(sessionA to flowA, sessionB to flowB),
                registry = registry,
                onSendParts = { id, parts, replyTo ->
                    sendAttempts += CapturedSendParts(id, parts, replyTo)
                    if (failSend.get()) {
                        throw UiServiceException(UiIssue.Connection)
                    }
                },
            )

            val input = description(R.string.elym_type_message)
            val add = description(R.string.elym_composer_add)
            val send = description(R.string.elym_send)

            // Compose rich draft in Session A.
            input.performTextInput("A前文")
            registry.nextResultUris = listOf(fileA)
            add.performClick()
            compose.onNodeWithText(label(R.string.chat_input_add_file)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("doc-a.pdf").fetchSemanticsNodes().isNotEmpty()
            }
            input.performTextInput("A尾文")

            // Switch to Session B: no cross-session draft leakage.
            compose.runOnUiThread { sessionIdState.value = sessionB }
            compose.waitForIdle()
            assertEditableText(input, "")
            compose.onAllNodesWithText("doc-a.pdf").assertCountEquals(0)
            input.performTextInput("B草稿")

            // Switch back to Session A: full draft preserved.
            compose.runOnUiThread { sessionIdState.value = sessionA }
            compose.waitForIdle()
            val previewStrip = compose.onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange),
            )
            previewStrip.performScrollToNode(hasText("A前文"))
            compose.onNodeWithText("A前文").assertIsDisplayed()
            previewStrip.performScrollToNode(hasText("doc-a.pdf"))
            compose.onNodeWithText("doc-a.pdf").assertIsDisplayed()
            assertEditableText(input, "A尾文")

            // Running turn hides preview and media actions, then restores draft when Idle.
            flowA.value = Conversation(generating = true, canPauseTurn = true, canSteerTurn = true)
            compose.waitForIdle()
            compose.onAllNodesWithText("doc-a.pdf").assertCountEquals(0)
            add.performClick()
            compose.waitForIdle()
            compose.onAllNodesWithText(label(R.string.elym_add_image)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.chat_input_add_audio)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.chat_input_add_video)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.chat_input_add_file)).assertCountEquals(0)
            compose.onNodeWithText(label(R.string.elym_composer_commands)).assertIsDisplayed()

            flowA.value = Conversation()
            compose.waitForIdle()
            previewStrip.performScrollToNode(hasText("doc-a.pdf"))
            compose.onNodeWithText("doc-a.pdf").assertIsDisplayed()
            assertEditableText(input, "A尾文")

            // Send failure preserves all segments and text in Session A.
            send.assertIsEnabled().performClick()
            compose.waitUntil(5_000) { sendAttempts.size == 1 }
            compose.waitForIdle()
            previewStrip.performScrollToNode(hasText("A前文"))
            compose.onNodeWithText("A前文").assertIsDisplayed()
            previewStrip.performScrollToNode(hasText("doc-a.pdf"))
            compose.onNodeWithText("doc-a.pdf").assertIsDisplayed()
            assertEditableText(input, "A尾文")
        } finally {
            unmount()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun readOnlyWechatConversationKeepsComposerAndManualReplyHidden() {
        val sessionId = "session-w19-wechat-ro"
        val flow = MutableStateFlow(
            Conversation(
                messages = listOf(ChatMessage(id = "wx-1", text = "微信入站消息", assistant = false)),
                readOnly = true,
                platformChannelId = WechatPluginId,
                externalConversationId = "wx:owner",
                externalConversationKind = ExternalConversationKind.PRIVATE,
            ),
        )
        val registry = FakePickerRegistry { compose.activity }

        try {
            mountChatPage(
                sessionIdState = mutableStateOf(sessionId),
                conversations = mapOf(sessionId to flow),
                registry = registry,
                main = false,
            )

            compose.onNodeWithText(label(R.string.elym_qq_read_only)).assertIsDisplayed()
            compose.onAllNodesWithContentDescription(label(R.string.elym_type_message)).assertCountEquals(0)
            compose.onAllNodesWithContentDescription(label(R.string.elym_composer_add)).assertCountEquals(0)
            compose.onAllNodesWithContentDescription(label(R.string.elym_send)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.mr_reply)).assertCountEquals(0)
        } finally {
            unmount()
        }
    }

    private fun mountChatPage(
        sessionIdState: MutableState<String>,
        conversations: Map<String, MutableStateFlow<Conversation>>,
        registry: FakePickerRegistry,
        main: Boolean = true,
        onSendParts: suspend (String, List<ChatInputPart>, String?) -> Unit = { _, _, _ -> },
        onLegacySend: (String) -> Unit = {},
    ) {
        val persona = PersonaCard(id = "persona-w19-input", name = "Input Persona")
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val platformActionConfirmations = MutableStateFlow(emptyList<PlatformActionConfirmation>())
                override fun conversation(sessionId: String) =
                    conversations[sessionId] ?: MutableStateFlow(Conversation())
                override fun sessions(personaId: String) = flowOf(emptyList<ConversationSummary>())
                override val commandNames = flowOf(mapOf(ChatCommand.Help to ChatCommand.Help.defaultName))
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
                override fun manualReplyTarget(sessionId: String, messageId: String) = flowOf(null)
                override suspend fun send(sessionId: String, text: String, image: Uri?) {
                    onLegacySend(sessionId)
                    val parts = buildList {
                        if (image != null) add(ChatInputPart.Attachment(image, ChatMediaKind.IMAGE))
                        if (text.isNotEmpty()) add(ChatInputPart.Text(text))
                    }
                    onSendParts(sessionId, parts, null)
                }
                override suspend fun sendParts(
                    sessionId: String,
                    parts: List<ChatInputPart>,
                    replyToMessageId: String?,
                ) {
                    onSendParts(sessionId, parts, replyToMessageId)
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        ChatPage(
                            model = model,
                            persona = persona,
                            id = sessionIdState.value,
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
        }
        compose.waitForIdle()
    }

    private fun createTempTestDir(): File =
        File(compose.activity.cacheDir, "w19-input-ui-test-${UUID.randomUUID()}").apply { mkdirs() }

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

    private fun writeDummyFile(dir: File, fileName: String, sizeBytes: Long): Uri {
        val file = File(dir, fileName)
        RandomAccessFile(file, "rw").use { it.setLength(sizeBytes) }
        return Uri.fromFile(file)
    }

    private fun assertEditableText(node: androidx.compose.ui.test.SemanticsNodeInteraction, expected: String) {
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(expected)))
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun description(resource: Int) = compose.onNodeWithContentDescription(label(resource))

    private fun unmount() {
        compose.activityRule.scenario.onActivity { activity -> activity.setContent {} }
        compose.waitForIdle()
    }
}

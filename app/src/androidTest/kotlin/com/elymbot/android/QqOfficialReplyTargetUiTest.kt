package com.elymbot.android

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPendingDelivery
import com.elymbot.android.ui.ChatDeliveryStatus
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.LocalDynamicPlatformNames
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqOfficialReplyTargetUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val appId = "app-${"A".repeat(160)}"
    private val openId = "openid-${"U".repeat(160)}"
    private val remoteMessageId = "message-${"M".repeat(160)}"
    private val installation = ToolInstallationIdentity("qq-official", "install-${"I".repeat(160)}")
    private val target = MessageReference(
        MessageRoute(
            channelId = "qq-official",
            conversationId = openId,
            accountId = appId,
            actorId = openId,
            installationIdentity = installation,
            scene = PlatformMessageScene.PRIVATE,
        ),
        messageId = remoteMessageId,
        rootMessageId = remoteMessageId,
        parentMessageId = remoteMessageId,
    )

    @Test
    fun privateChatShowsFriendlyTargetAndSendsToOriginalRoute() {
        var names by mutableStateOf(mapOf("qq-official" to "QQ 官方机器人"))
        val conversation = MutableStateFlow(
            Conversation(messages = listOf(ChatMessage("local-message", "合成私聊内容", author = openId))),
        )
        val calls = mutableListOf<Triple<String, String, Pair<MessageReference, String>>>()
        mount(conversation, { names }) { original ->
            object : ElymBotUiService by original {
                override fun conversation(sessionId: String) = conversation
                override fun manualReplyTarget(sessionId: String, messageId: String) = flowOf(target)
                override fun platformConversationHosting(sessionId: String, messageId: String) = flowOf(null)
                override suspend fun sendManualReply(
                    sessionId: String, messageId: String, expectedTarget: MessageReference, text: String,
                ): PlatformUiActionResult {
                    calls += Triple(sessionId, messageId, expectedTarget to text)
                    return PlatformUiActionResult.Completed
                }
            }
        }

        compose.onNodeWithText("QQ 官方机器人 · 私聊").assertExists()
        assertIdentifiersHidden()
        compose.runOnIdle { names = emptyMap() }
        compose.onNodeWithText("外部平台 · 私聊").assertExists()
        assertIdentifiersHidden()
        compose.runOnIdle { names = mapOf("qq-official" to "QQ 官方机器人") }
        compose.onNodeWithText("人工代回复").performScrollTo().performClick()
        compose.onNode(hasText("QQ 官方机器人 · 私聊") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasText("合成私聊内容") and hasAnyAncestor(isDialog())).assertExists()
        assertIdentifiersHidden()
        compose.onNodeWithContentDescription("回复内容").performScrollTo().performTextInput("合成回复")
        compose.onNodeWithText("发送代回复").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(Triple("main", "local-message", target to "合成回复")), calls)
        }
    }

    @Test
    fun removingOneFailedManualReplyLeavesOtherTargetsAndDoesNotRetry() {
        fun delivery(id: String, channel: String, scene: PlatformMessageScene, status: ChatDeliveryStatus, preview: String) =
            ChatPendingDelivery(
                id = id, messageId = "message-$id", targetKey = "manual:$id", kind = "PLATFORM",
                channelId = channel, conversationId = openId, accountId = appId, status = status,
                availableAtEpochMillis = 1L, scene = scene, manual = true, retryable = status == ChatDeliveryStatus.Failed,
                manualPreview = preview,
            )
        val first = delivery("first", "qq-official", PlatformMessageScene.PRIVATE, ChatDeliveryStatus.Failed, "FIRST_FAILED")
        val second = delivery("second", "qq-official", PlatformMessageScene.PRIVATE, ChatDeliveryStatus.Failed, "SECOND_FAILED")
        val other = delivery("other", "telegram", PlatformMessageScene.GROUP, ChatDeliveryStatus.Failed, "OTHER_FAILED")
        val unknown = delivery("unknown", "telegram", PlatformMessageScene.PRIVATE, ChatDeliveryStatus.Unknown, "UNKNOWN")
        val conversation = MutableStateFlow(Conversation(pendingDeliveries = listOf(first, second, other, unknown)))
        val removals = mutableListOf<Triple<String, String, String>>()
        val retries = mutableListOf<Pair<String, String>>()
        mount(conversation, { mapOf("qq-official" to "QQ 官方机器人", "telegram" to "Telegram") }) { original ->
            object : ElymBotUiService by original {
                override fun conversation(sessionId: String) = conversation
                override suspend fun dismissFailedDelivery(sessionId: String, messageId: String, deliveryId: String) {
                    removals += Triple(sessionId, messageId, deliveryId)
                    conversation.value = conversation.value.copy(
                        pendingDeliveries = conversation.value.pendingDeliveries.filterNot { it.id == deliveryId },
                    )
                }
                override suspend fun retryDelivery(messageId: String, deliveryId: String) {
                    retries += messageId to deliveryId
                }
            }
        }
        val firstStatus = "QQ 官方机器人 · 私聊：发送失败"
        val secondStatus = "Telegram · 群聊：发送失败"
        val unknownStatus = "Telegram · 私聊：送达状态未知"
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("SECOND_FAILED"))
        compose.onNodeWithText("SECOND_FAILED").assertExists()
        assertIdentifiersHidden()
        compose.onNode(
            hasContentDescription("移除发往QQ 官方机器人 · 私聊的失败记录") and
                hasParent(hasAnyDescendant(hasText("SECOND_FAILED"))),
            useUnmergedTree = true,
        ).performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("FIRST_FAILED"))
        compose.onNodeWithText("FIRST_FAILED").assertExists()
        compose.onNodeWithText(firstStatus).assertExists()
        compose.onAllNodesWithText("SECOND_FAILED").assertCountEquals(0)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(secondStatus))
        compose.onNodeWithText(secondStatus).assertExists()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(unknownStatus))
        compose.onNodeWithText(unknownStatus).assertExists()
        compose.onAllNodesWithContentDescription("移除发往Telegram · 私聊的失败记录").assertCountEquals(0)
        compose.runOnIdle {
            assertEquals(listOf(Triple("main", second.messageId, second.id)), removals)
            assertEquals(emptyList<Pair<String, String>>(), retries)
            assertEquals(listOf(first, other, unknown), conversation.value.pendingDeliveries)
        }
    }

    private fun assertIdentifiersHidden() {
        listOf(appId, openId, remoteMessageId, installation.instanceId, "qq-official").forEach { identifier ->
            compose.onAllNodesWithText(identifier, substring = true).assertCountEquals(0)
            compose.onAllNodesWithContentDescription(identifier, substring = true).assertCountEquals(0)
        }
    }

    private fun mount(
        conversation: MutableStateFlow<Conversation>,
        names: () -> Map<String, String>,
        wrap: (ElymBotUiService) -> ElymBotUiService,
    ) {
        compose.activityRule.scenario.onActivity { activity ->
            val original = (activity.application as ElymBotApplication).uiService
            val wrapped = wrap(original)
            val service = object : ElymBotUiService by wrapped {
                override val commandNames = flowOf(emptyMap<com.elymbot.android.ui.ChatCommand, String>())
                override val platformActionConfirmations = MutableStateFlow(emptyList<com.elymbot.android.ui.PlatformActionConfirmation>())
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
            }
            val model = ElymBotViewModel(service)
            val persona = PersonaCard(id = "persona", name = "合成人格")
            val configuration = Configuration(activity.resources.configuration).apply {
                setLocale(Locale.SIMPLIFIED_CHINESE)
            }
            val localized = activity.createConfigurationContext(configuration)
            activity.setContent {
                CompositionLocalProvider(
                    LocalContext provides localized,
                    LocalConfiguration provides configuration,
                    LocalActivityResultRegistryOwner provides activity,
                    LocalDynamicPlatformNames provides names(),
                ) {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        ChatPage(
                            model = model, persona = persona, id = "main", title = persona.name,
                            main = true, personas = listOf(persona), back = {}, current = true,
                            onSessions = {}, onEdit = {}, onDelete = {}, onRename = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }
}

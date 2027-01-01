package com.elymbot.android

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.MotionMode
import com.elymbot.android.ui.AppGuideState
import com.elymbot.android.ui.AppGuideStatus
import com.elymbot.android.ui.AppUpdateState
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.ElymBotApp
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.ProbeStatus
import com.elymbot.core.contract.ScheduledTask
import com.elymbot.core.contract.ScheduledTaskCreationSource
import com.elymbot.core.contract.ScheduledTaskEndCondition
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import com.elymbot.core.contract.ScheduledTaskSnapshot
import com.elymbot.core.contract.ScheduledTaskState
import com.elymbot.core.contract.ScheduledTaskUiState
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScheduledTaskChatCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun viewOpensMatchingTaskAndBackRestoresMainChat() {
        val mode = MotionMode.REDUCED
        val persona = PersonaCard(id = "p-main", name = "Test Persona")
        val mainSummary = ConversationSummary(id = "main-session", personaId = persona.id, title = persona.name)
        val task = ScheduledTask(
            id = "task-a13", revision = 1, title = "Morning Briefing", prompt = "Summarize updates",
            startLocalDateTime = LocalDateTime.parse("2030-01-01T08:00"), timeZoneId = "UTC",
            repeatRule = ScheduledTaskRepeatRule.Daily, endCondition = ScheduledTaskEndCondition.Never,
            enabled = true, nextRunAt = Instant.parse("2030-01-01T08:00:00Z"),
            creationSource = ScheduledTaskCreationSource.APP,
            createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH,
        )
        val other = task.copy(id = "other", title = "Other", prompt = "Other prompt")
        val uiState = ScheduledTaskUiStateResult.Visible(
            ScheduledTaskUiState(
                snapshot = ScheduledTaskSnapshot(tasks = listOf(other, task), runs = emptyList(), capturedAt = Instant.EPOCH),
                pendingConfirmations = emptyList(),
                firstTaskCreated = true,
                guideSkipped = true,
                dataRevision = 1L,
            ),
        )
        val updates = MutableStateFlow(uiState)
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override val appUpdate = flowOf(AppUpdateState())
                override val appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))
                override val personas = flowOf(listOf(persona))
                override val mainSession = flowOf(mainSummary)
                override fun conversation(sessionId: String) = flowOf(
                    Conversation(messages = listOf(ChatMessage("card", task.title, assistant = true, scheduledTaskId = task.id))),
                )
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(sessionId == mainSummary.id)
                override fun scheduledTaskReadingPlans(sessionId: String) =
                    flowOf(emptyMap<String, com.elymbot.core.contract.ScheduledTaskReadingPlan>())
                override fun scheduledReadingOptions(sessionId: String) =
                    flowOf(emptyList<com.elymbot.android.ui.ScheduledReadingOption>())
                override fun scheduledTaskUiState(sessionId: String, taskId: String?) = updates
            }
            activity.viewModelStore.clear()
            activity.setContent {
                key(service, mode) {
                    ElymBotApp(
                        service, AppearanceMode.LIGHT, darkTheme = false, motionMode = mode,
                        onAppearanceModeChange = {},
                    )
                }
            }
        }

        val personaCard = hasText(persona.name) and hasClickAction()
        compose.waitUntil("gallery persona card rendered", timeoutMillis = 5_000) {
            compose.onAllNodes(personaCard).fetchSemanticsNodes().size == 1
        }
        compose.onNode(personaCard).performClick()

        val view = compose.activity.getString(R.string.elym_task_card_view)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText(view)).fetchSemanticsNodes().size == 1
        }
        val menu = compose.activity.getString(R.string.elym_chat_menu)
        val center = compose.activity.getString(R.string.tc_center)
        val legacy = compose.activity.getString(R.string.elym_scheduled_tasks)
        compose.onNodeWithContentDescription(menu).performClick()
        compose.onNodeWithText(legacy).assertExists()
        compose.onNodeWithText(center).performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText(other.title)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(center).assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.elym_back)).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText(view)).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithContentDescription(menu).assertIsDisplayed()
        for ((state, label) in listOf(
            ScheduledTaskState.RUNNING to R.string.elym_task_enabled,
            ScheduledTaskState.PAUSED to R.string.elym_task_paused,
            ScheduledTaskState.DEPENDENCY_MISSING to R.string.elym_task_paused,
            ScheduledTaskState.COMPLETED to R.string.elym_task_ended,
        )) {
            val snapshot = uiState.state.snapshot.copy(tasks = listOf(other, task.copy(state = state)))
            updates.value = uiState.copy(state = uiState.state.copy(snapshot = snapshot))
            val text = compose.activity.getString(label)
            compose.waitUntil("task card state $state", timeoutMillis = 5_000) {
                compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
            }
        }
        compose.onNodeWithText(view).assertIsDisplayed().performClick()
        compose.onNodeWithText(task.prompt).assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText(task.prompt)).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(view).assertIsDisplayed()
        compose.onNodeWithText(task.title).assertIsDisplayed()
    }
}

package com.elymbot.android.ui

import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.ui.unit.Density
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.rememberCoroutineScope
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.R
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.MotionMode
import com.elymbot.android.diagnostics.AndroidDiagnosticService
import com.elymbot.android.diagnostics.DiagnosticRepairTarget
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsSnapshot
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import com.elymbot.android.runtime.background.BackgroundSettingsActionResult
import com.elymbot.android.runtime.background.BackgroundSystemStatus
import com.elymbot.android.runtime.background.ForegroundServiceObservation
import com.elymbot.android.runtime.background.PlatformNotificationRouteRequest
import com.elymbot.android.runtime.background.PlatformNotificationSessionRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun needsPlatformPersona(mainId: String?, installed: List<InstalledPluginSummary>): Boolean =
    mainId == null && installed.any {
        it.isActivePlatform || it.pluginId in setOf(QqPluginId, WechatPluginId, BotPluginId, QrBotPluginId)
    }

internal class ElymBotViewModel(val service: ElymBotUiService) : ViewModel() {
    val communityTypeSave = CommunityTypeSave()
    var issue by mutableStateOf<UiIssue?>(null)
        private set

    fun clearIssue() { issue = null }

    fun perform(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: UiServiceException) {
                issue = failure.issue
            } catch (_: Exception) {
                issue = UiIssue.Failed
            }
        }
    }
}

internal enum class Page(val title: Int, val icon: Int) {
    Gallery(R.string.elym_persona, R.drawable.elym_person),
    Models(R.string.elym_config, R.drawable.elym_sliders),
    Platform(R.string.elym_platform, R.drawable.elym_platform),
    Community(R.string.pa_settings, R.drawable.elym_platform),
    Bot(R.string.tp_title, R.drawable.elym_platform),
    BotPermissions(R.string.tp_title, R.drawable.elym_lock),
    QrBot(R.string.elym_platform, R.drawable.elym_platform),
    QrBotPermissions(R.string.tp_title, R.drawable.elym_lock),
    Wechat(R.string.tp_wechat, R.drawable.elym_platform),
    WechatPermissions(R.string.tp_title, R.drawable.elym_lock),
    Qq(R.string.elym_plugin_qq, R.drawable.elym_platform),
    QqRules(R.string.elym_qq_rules, R.drawable.elym_sliders),
    Plugins(R.string.elym_plugins, R.drawable.elym_plugin),
    PluginConfiguration(R.string.elym_config, R.drawable.elym_sliders),
    PluginDetail(R.string.elym_plugins, R.drawable.elym_plugin),
    Settings(R.string.elym_settings, R.drawable.elym_settings),
    ToolPermissions(R.string.tp_title, R.drawable.elym_lock),
    CacheSettings(R.string.cache_title, R.drawable.elym_box),
    MaterialSpace(R.string.media_space_title, R.drawable.elym_box),
    BackgroundSettings(R.string.elym_bg_settings_title, R.drawable.elym_lock),
    About(R.string.elym_about, R.drawable.elym_settings),
    Faq(R.string.elym_faq, R.drawable.elym_info),
    Diagnostics(R.string.elym_diag_title, R.drawable.elym_info),
    AppSetup(R.string.elym_guide_title, R.drawable.elym_sliders),
    ScheduledTasks(R.string.elym_scheduled_tasks, R.drawable.elym_clock),
    ScheduledTaskDetail(R.string.elym_task_detail, R.drawable.elym_clock),
    Chat(R.string.elym_chat, R.drawable.elym_chat),
    Sessions(R.string.elym_sessions, R.drawable.elym_chat),
}

internal enum class NavTransitionKind {
    Tab,
    Forward,
    Container,
    Back,
}

internal fun materialSlideDirection(kind: NavTransitionKind, reverseTab: Boolean): Int = when (kind) {
    NavTransitionKind.Back -> -1
    NavTransitionKind.Tab -> if (reverseTab) -1 else 1
    NavTransitionKind.Forward, NavTransitionKind.Container -> 1
}

// Move both opaque pages by exactly one width on the same timeline.
internal fun AnimatedContentTransitionScope<*>.materialPageTransition(
    kind: NavTransitionKind,
    reducedMotion: Boolean,
    reverseTab: Boolean = false,
): ContentTransform {
    if (reducedMotion) return (EnterTransition.None togetherWith ExitTransition.None).using(null)
    val duration = when (kind) {
        NavTransitionKind.Back -> ElymBotMotion.PageBackOutMillis
        NavTransitionKind.Tab -> ElymBotMotion.PageTabMillis
        NavTransitionKind.Forward, NavTransitionKind.Container -> ElymBotMotion.PageForwardMillis
    }
    val sign = materialSlideDirection(kind, reverseTab)
    val enter = slideInHorizontally(tween(duration, easing = ElymBotMotion.EaseEffects)) { sign * it }
    val exit = slideOutHorizontally(tween(duration, easing = ElymBotMotion.EaseEffects)) { -sign * it }
    return (enter togetherWith exit).using(null)
}

internal fun AnimatedContentTransitionScope<*>.pageTransition(
    kind: NavTransitionKind,
    reducedMotion: Boolean,
    density: Density,
): ContentTransform = if (reducedMotion) {
    (EnterTransition.None togetherWith ExitTransition.None).using(null)
} else {
    val enter: EnterTransition
    val exit: ExitTransition
    val zIndex: Float
    when (kind) {
        NavTransitionKind.Container -> {
            val d = ElymBotMotion.PageContainerMillis
            val ease = ElymBotMotion.SpringSpatialEasing
            enter = slideInVertically(tween(d, easing = ease)) { with(density) { 26.dp.roundToPx() } } +
                scaleIn(tween(d, easing = ease), initialScale = 0.91f, transformOrigin = TransformOrigin(0.5f, 0.5f)) +
                fadeIn(tween(160, easing = ElymBotMotion.EaseEffects), initialAlpha = 0.84f)
            exit = ExitTransition.KeepUntilTransitionsFinished
            zIndex = 2f
        }
        NavTransitionKind.Forward -> {
            val d = ElymBotMotion.PageForwardMillis
            val ease = ElymBotMotion.SpringForwardEasing
            enter = slideInHorizontally(tween(d, easing = ease)) { with(density) { 30.dp.roundToPx() } } +
                scaleIn(tween(d, easing = ease), initialScale = 0.972f) +
                fadeIn(tween(180, easing = ElymBotMotion.EaseEffects), initialAlpha = 0.80f)
            exit = ExitTransition.KeepUntilTransitionsFinished
            zIndex = 2f
        }
        NavTransitionKind.Tab -> {
            val d = ElymBotMotion.PageTabMillis
            val ease = ElymBotMotion.SpringTabEasing
            enter = slideInVertically(tween(d, easing = ease)) { with(density) { 11.dp.roundToPx() } } +
                scaleIn(tween(d, easing = ease), initialScale = 0.985f) +
                fadeIn(tween(180, easing = ElymBotMotion.EaseEffects), initialAlpha = 0.72f)
            exit = ExitTransition.KeepUntilTransitionsFinished
            zIndex = 2f
        }
        NavTransitionKind.Back -> {
            enter = scaleIn(tween(ElymBotMotion.PageBackInMillis, easing = ElymBotMotion.SpringBackInEasing), initialScale = 0.955f) +
                fadeIn(tween(240, easing = ElymBotMotion.EaseEffects), initialAlpha = 0.82f)
            exit = slideOutHorizontally(tween(ElymBotMotion.PageBackOutMillis, easing = ElymBotMotion.SpringBackOutEasing)) {
                with(density) { 40.dp.roundToPx() }
            } +
                scaleOut(tween(ElymBotMotion.PageBackOutMillis, easing = ElymBotMotion.SpringBackOutEasing), targetScale = 0.88f) +
                fadeOut(tween(240, easing = ElymBotMotion.SpringBackOutEasing))
            zIndex = 0f
        }
    }
    ContentTransform(enter, exit, targetContentZIndex = zIndex, sizeTransform = null)
}

internal class PageBackGesture {
    val progress = Animatable(0f)
    var fromRight by mutableStateOf(false)

    fun pageModifier(reducedMotion: Boolean): Modifier = Modifier
        .fillMaxSize()
        .clipToBounds()
        .graphicsLayer {
            val gestureProgress = if (reducedMotion) 0f else progress.value
            if (gestureProgress > 0.001f) {
                val s = 1f - gestureProgress * 0.12f
                scaleX = s
                scaleY = s
                val dir = if (fromRight) -1f else 1f
                translationX = dir * gestureProgress * 36.dp.toPx()
                shadowElevation = gestureProgress * 24.dp.toPx()
                shape = RoundedCornerShape((gestureProgress * 30f).dp)
                clip = true
            }
        }
}

@Composable
internal fun rememberPageBackGesture(enabled: Boolean, reducedMotion: Boolean, back: () -> Unit): PageBackGesture {
    val gesture = remember { PageBackGesture() }
    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        try {
            progressFlow.collect { event ->
                gesture.fromRight = event.swipeEdge == BackEventCompat.EDGE_RIGHT
                if (!reducedMotion) {
                    gesture.progress.snapTo(event.progress.coerceIn(0f, 1f))
                }
            }
            gesture.progress.snapTo(0f)
            back()
        } catch (cancelled: CancellationException) {
            if (reducedMotion) {
                gesture.progress.snapTo(0f)
            } else {
                gesture.progress.animateTo(0f, ElymBotMotion.plushSpring())
            }
            throw cancelled
        }
    }
    return gesture
}

@Composable
internal fun BoxScope.PageBackIndicator(gesture: PageBackGesture, reducedMotion: Boolean) {
    if (!reducedMotion && gesture.progress.value > 0.01f) {
        PredictiveBackEdgeDroplet(
            progress = gesture.progress.value,
            fromRight = gesture.fromRight,
            modifier = Modifier
                .align(if (gesture.fromRight) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 8.dp),
        )
    }
}

internal fun resolveNavTransitionKind(
    current: Destination,
    next: Destination,
    returning: Boolean = false,
    container: Boolean = false,
): NavTransitionKind = when {
    returning -> NavTransitionKind.Back
    container -> NavTransitionKind.Container
    next.depth == 0 -> if (current.depth > 0) NavTransitionKind.Back else NavTransitionKind.Tab
    else -> NavTransitionKind.Forward
}

internal fun resolveNotificationNavigationTarget(
    current: Destination,
    route: PlatformNotificationSessionRoute,
    mainSessionId: String?,
): Destination? {
    val isMainSession = mainSessionId != null && route.sessionId == mainSessionId
    val alreadyViewingTarget = current.page == Page.Chat &&
        current.displayedChatId == route.sessionId &&
        if (isMainSession) {
            current.sessionId == null
        } else {
            current.sessionId == route.sessionId && current.ownerId == route.ownerId
        }
    if (alreadyViewingTarget) return null
    return if (isMainSession) {
        Destination(page = Page.Chat, mainId = route.sessionId)
    } else {
        Destination(page = Page.Chat, ownerId = route.ownerId, sessionId = route.sessionId)
    }
}

internal data class Destination(
    val page: Page = Page.Gallery,
    val mainId: String? = null,
    val ownerId: String? = null,
    val sessionId: String? = null,
    val title: String = "",
    val pluginId: String? = null,
    val pluginPublisherId: String? = null,
    val taskId: String? = null,
    val transition: NavTransitionKind = NavTransitionKind.Tab,
    val backPages: List<Page> = emptyList(),
    val rulesEntry: Int = 0,
    val tools: Boolean = false,
    val anchorMessageId: String? = null,
    val anchorRecordId: String? = null,
    val taskOrigin: Destination? = null,
    val dailyBrowsing: Boolean = false,
) {
    val depth: Int
        get() {
            if (taskOrigin != null) return taskOrigin.depth + when (page) {
                Page.ScheduledTaskDetail, Page.PluginDetail -> 2
                else -> 1
            }
            val sessionsDepth = if (mainId == null) 1 else 2
            return when (page) {
                Page.Chat -> if (backPages.isNotEmpty()) 1 + backPages.size else if (sessionId == null) 1 else sessionsDepth + 1
                Page.Sessions -> sessionsDepth
                Page.ToolPermissions, Page.CacheSettings, Page.MaterialSpace, Page.About, Page.Faq -> 1
                Page.BackgroundSettings -> 1 + backPages.size
                Page.Diagnostics -> if (backPages.isEmpty()) 2 else 1 + backPages.size
                Page.Models, Page.Plugins -> if (backPages.isEmpty()) 0 else 1 + backPages.size
                Page.PluginDetail -> if (backPages.isEmpty()) 1 else 2 + backPages.size
                Page.BotPermissions, Page.QrBotPermissions, Page.WechatPermissions -> 2 + backPages.size
                Page.Bot, Page.QrBot, Page.Wechat, Page.Qq -> 1 + backPages.size
                Page.Community, Page.PluginConfiguration -> back().depth + 1
                Page.QqRules -> if (backPages.lastOrNull() in listOf(Page.Models, Page.ToolPermissions)) back().depth + 1 else 2 + backPages.size
                Page.AppSetup -> 1 + backPages.size
                Page.ScheduledTasks -> 2 + backPages.size
                Page.ScheduledTaskDetail -> 3 + backPages.size
                else -> 0
            }
        }
    val displayedChatId: String? get() = if (page == Page.Chat) sessionId ?: mainId else null
    val key: String get() = "${page.name}:$mainId:$ownerId:$sessionId" +
        (if (pluginId != null) ":$pluginId" else "") +
        (if (pluginPublisherId != null) ":$pluginPublisherId" else "") +
        (if (taskOrigin != null) ":$dailyBrowsing:${taskOrigin.key}" else "") +
        (if (taskId != null) ":$taskId" else "") +
        (if (backPages.isEmpty()) "" else backPages.joinToString(prefix = ":")) +
        (if (page == Page.QqRules) ":$rulesEntry:$tools" else "") +
        (if (anchorMessageId != null) ":anchor=$anchorMessageId:${anchorRecordId.orEmpty()}" else "")

    fun back(): Destination = when (page) {
        Page.Bot, Page.QrBot, Page.Wechat -> if (backPages.lastOrNull() == Page.PluginDetail) {
            Destination(Page.PluginDetail, pluginId = pluginId, pluginPublisherId = pluginPublisherId, backPages = backPages.dropLast(1))
        } else Destination(Page.Platform)
        Page.Community -> if (backPages.isEmpty()) Destination(Page.Platform) else copy(page = Page.PluginConfiguration).back()
        Page.PluginConfiguration -> if (backPages.lastOrNull() == Page.PluginDetail) {
            Destination(Page.PluginDetail, pluginId = pluginId, pluginPublisherId = pluginPublisherId, backPages = backPages.dropLast(1))
        } else Destination(Page.Models, backPages = backPages.dropLast(1))
        Page.QqRules -> when (val parent = backPages.lastOrNull()) {
            Page.Models, Page.ToolPermissions -> Destination(parent, backPages = backPages.dropLast(1))
            else -> copy(page = Page.Qq, tools = false)
        }
        Page.BotPermissions -> copy(page = Page.Bot)
        Page.QrBotPermissions -> copy(page = Page.QrBot)
        Page.WechatPermissions -> copy(page = Page.Wechat)
        Page.PluginDetail -> Destination(Page.Plugins, backPages = backPages, taskOrigin = taskOrigin)
        Page.ScheduledTaskDetail -> copy(page = Page.ScheduledTasks, taskId = null)
        else -> taskOrigin ?: backPages.lastOrNull()?.let { Destination(it, backPages = backPages.dropLast(1)) } ?: when (page) {
            Page.Chat -> if (sessionId == null) Destination() else copy(page = Page.Sessions, sessionId = null, title = "")
            Page.Sessions -> if (mainId == null) Destination() else copy(page = Page.Chat, ownerId = null)
            Page.ToolPermissions, Page.CacheSettings, Page.MaterialSpace, Page.About, Page.Faq, Page.BackgroundSettings -> Destination(Page.Settings)
            Page.ScheduledTasks -> Destination(Page.Chat, mainId = mainId)
            Page.Diagnostics -> Destination(Page.Faq)
            Page.Qq -> Destination(Page.Platform)
            else -> Destination()
        }
    }

    companion object {
        val Saver = listSaver<Destination, String>(
            save = { encode(it) },
            restore = { decode(it) },
        )

        private fun encode(destination: Destination): List<String> {
            destination.taskOrigin?.let { origin ->
                val frame = encode(destination.copy(taskOrigin = null))
                return listOf("center", frame.size.toString(), destination.dailyBrowsing.toString()) + frame + encode(origin)
            }
            return run {
                val itemId = when (destination.page) {
                    Page.Bot, Page.BotPermissions, Page.QrBot, Page.QrBotPermissions, Page.Wechat, Page.WechatPermissions, Page.PluginDetail, Page.Community, Page.PluginConfiguration -> listOf(destination.pluginId.orEmpty())
                    Page.QqRules -> listOf(destination.tools.toString())
                    Page.ScheduledTaskDetail -> listOf(destination.taskId.orEmpty())
                    else -> emptyList()
                }
                // An empty entry separates publisher or anchor metadata from the saved back stack.
                val metadata = when {
                    destination.pluginPublisherId != null -> listOf("", destination.pluginPublisherId)
                    destination.page == Page.Chat && destination.anchorMessageId != null ->
                        listOf("", destination.anchorMessageId, destination.anchorRecordId.orEmpty())
                    else -> emptyList()
                }
                listOf(
                    destination.page.name,
                    destination.mainId.orEmpty(),
                    destination.ownerId.orEmpty(),
                    destination.sessionId.orEmpty(),
                    destination.title,
                ) + itemId + destination.backPages.map(Page::name) + metadata
            }
        }

        private fun decode(saved: List<String>): Destination {
            if (saved.first() == "center") {
                val end = 3 + saved[1].toInt()
                return decode(saved.subList(3, end)).copy(taskOrigin = decode(saved.drop(end)), dailyBrowsing = saved[2].toBoolean())
            }
            return run {
                val page = saved[0]
                val main = saved[1]
                val owner = saved[2]
                val session = saved[3]
                val title = saved[4]
                val restoredPage = Page.valueOf(page)
                val isPluginDetail = restoredPage in listOf(Page.PluginDetail, Page.Community, Page.PluginConfiguration, Page.Bot, Page.BotPermissions, Page.QrBot, Page.QrBotPermissions, Page.Wechat, Page.WechatPermissions)
                val savedTools = saved.getOrNull(5)?.takeIf { restoredPage == Page.QqRules }?.toBooleanStrictOrNull()
                val isTaskDetail = restoredPage == Page.ScheduledTaskDetail
                val hasItemId = isPluginDetail || isTaskDetail || savedTools != null
                val pluginId = saved.getOrNull(5)?.takeIf { isPluginDetail && it.isNotEmpty() }
                val taskId = saved.getOrNull(5)?.takeIf { isTaskDetail && it.isNotEmpty() }
                val savedTail = saved.drop(if (hasItemId) 6 else 5)
                val backPages = savedTail.takeWhile { it.isNotEmpty() }
                val pluginPublisherId = savedTail.getOrNull(backPages.size + 1)?.takeIf { isPluginDetail && it.isNotEmpty() }
                val anchorMessageId = savedTail.getOrNull(backPages.size + 1)?.takeIf { restoredPage == Page.Chat && it.isNotEmpty() }
                val anchorRecordId = savedTail.getOrNull(backPages.size + 2)?.takeIf { restoredPage == Page.Chat && it.isNotEmpty() }
                // Earlier versions opened configuration over the current chat.
                val target = if (restoredPage == Page.Models && (main.isNotEmpty() || session.isNotEmpty())) Page.Chat else restoredPage
                Destination(
                    page = target,
                    mainId = main.ifEmpty { null },
                    ownerId = owner.ifEmpty { null },
                    sessionId = session.ifEmpty { null },
                    title = title,
                    pluginId = pluginId,
                    pluginPublisherId = pluginPublisherId,
                    taskId = taskId,
                    tools = savedTools == true,
                    backPages = backPages.map(Page::valueOf),
                    anchorMessageId = anchorMessageId,
                    anchorRecordId = anchorRecordId,
                )
            }
        }
    }
}

private val RootPages = listOf(Page.Gallery, Page.Models, Page.Platform, Page.Plugins, Page.Settings)
private val NoPendingNotificationRoute: StateFlow<PlatformNotificationRouteRequest?> =
    MutableStateFlow<PlatformNotificationRouteRequest?>(null).asStateFlow()

@Composable
private fun rememberDiagnosticService(): AndroidDiagnosticService {
    val appContext = LocalContext.current.applicationContext
    val application = appContext as? ElymBotApplication
    return remember(application) {
        requireNotNull(application) {
            "DiagnosticsPage requires ElymBotApplication.diagnosticService or an explicit AndroidDiagnosticService."
        }.diagnosticService
    }
}

internal fun resolveBackgroundSettingsSummaryStatusRes(
    snapshot: AndroidBackgroundSettingsSnapshot,
): Int = when {
    snapshot.needsBackgroundSettingsAttention() -> R.string.elym_diag_status_attention
    snapshot.notificationPermission == BackgroundSystemStatus.UNKNOWN ||
        snapshot.appNotifications == BackgroundSystemStatus.UNKNOWN ||
        snapshot.batteryOptimization == BackgroundSystemStatus.UNKNOWN ||
        snapshot.appBackgroundRestriction == BackgroundSystemStatus.UNKNOWN ||
        snapshot.foregroundService == ForegroundServiceObservation.UNKNOWN -> R.string.elym_diag_status_unknown
    else -> R.string.elym_diag_status_ok
}

private suspend fun refreshLocalDiagnosticsBestEffort(diagnosticService: AndroidDiagnosticService) {
    try {
        diagnosticService.refreshLocalSnapshot()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ElymBotApp(
    service: ElymBotUiService,
    appearanceMode: AppearanceMode,
    darkTheme: Boolean,
    motionMode: MotionMode = MotionMode.STANDARD,
    onMotionModeChange: (MotionMode) -> Unit = {},
    onAppearanceModeChange: (AppearanceMode) -> Unit,
    pendingNotificationRoute: StateFlow<PlatformNotificationRouteRequest?>? = null,
    onConsumeNotificationRoute: (requestId: String, resolvedOwnerId: String?) -> PlatformNotificationSessionRoute? = { _, _ -> null },
    backgroundSettingsPort: BackgroundSettingsPort? = null,
    diagnosticService: AndroidDiagnosticService? = null,
    onLaunchBackgroundPermission: ((String) -> Unit)? = null,
    onLaunchBackgroundSettingsIntent: ((Intent) -> Unit)? = null,
    shouldRouteBackgroundPermissionToSettings: ((String) -> Boolean)? = null,
    diagnosticPlatformActions: DiagnosticPlatformActions? = null,
) {
    val model: ElymBotViewModel = viewModel { ElymBotViewModel(service) }
    val personas by service.personas.collectAsStateWithLifecycle(emptyList())
    val personaTags by service.personaTags.collectAsStateWithLifecycle(emptyList())
    val main by service.mainSession.collectAsStateWithLifecycle(null)
    val mainId = main?.id
    val tasksAvailability = remember(service, mainId) {
        mainId?.let(service::scheduledTasksAvailable) ?: flowOf(false)
    }
    val tasksAvailable by tasksAvailability.collectAsStateWithLifecycle(false)
    val appUpdate by service.appUpdate.collectAsStateWithLifecycle(AppUpdateState())
    val pluginManagement by service.pluginManagement.collectAsStateWithLifecycle(initialValue = null)
    val platformInstalledWithoutMain = needsPlatformPersona(mainId, pluginManagement?.installed.orEmpty())
    val selectedLaunchPlatformIds by service.selectedLaunchPlatformIds.collectAsStateWithLifecycle(emptySet())
    val platformState by key(service, mainId) {
        val updates = remember { mainId?.let(service::platformConnections) ?: flowOf<PlatformConnectionsState?>(null) }
        updates.collectAsStateWithLifecycle(initialValue = null)
    }
    val qqConnection = platformState?.takeIf { it.authorized }?.connections
        ?.firstOrNull { it.pluginId == QqPluginId && it.availability != PlatformAvailability.NotInstalled }
    val botConnection = platformState?.takeIf { it.authorized }?.connections
        ?.firstOrNull { it.pluginId == BotPluginId && it.availability != PlatformAvailability.NotInstalled }
    val qrBotConnection = platformState?.takeIf { it.authorized }?.connections
        ?.firstOrNull { it.pluginId == QrBotPluginId && it.availability != PlatformAvailability.NotInstalled }
    val wechatConnection = platformState?.takeIf { it.authorized }?.connections
        ?.firstOrNull { it.pluginId == WechatPluginId && it.availability != PlatformAvailability.NotInstalled }
    val qrBotDynamicName = rememberDynamicPluginName(
        service = service,
        sessionId = mainId,
        pluginId = QrBotPluginId,
        active = qrBotConnection?.enabled == true && qrBotConnection.availability == PlatformAvailability.Active,
    )
    val pages = accountPages(service, mainId, platformState)
    val communities = pages.communities
    val dynamicPlatformNames = buildMap {
        if (qrBotDynamicName != null) put(QrBotPluginId, qrBotDynamicName)
        communities.forEach { (id, account) -> put(id, account.name) }
    }
    val qqSettingsSession = mainId?.takeIf { qqConnection?.enabled == true }
    val qqAccountState = key(service, qqSettingsSession) {
        val policy = remember { qqSettingsSession?.let { service.platformAccountSettings(it, QqPluginId) } ?: flowOf(null) }
        policy.collectAsStateWithLifecycle(initialValue = null)
    }
    val qqPolicyState = key(service, qqSettingsSession) {
        val policy = remember { qqSettingsSession?.let(service::qqPlatformSettings) ?: flowOf(null) }
        policy.collectAsStateWithLifecycle(initialValue = null)
    }
    var dismissedUpdateId by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedUpdateId by rememberSaveable { mutableStateOf<String?>(null) }
    var updateSheetOpen by rememberSaveable { mutableStateOf(false) }
    val availableUpdate = appUpdate.availableUpdate?.takeIf { appUpdate.status == AppUpdateUiStatus.UpdateAvailable }
    val visibleUpdate = availableUpdate?.takeIf { it.id != dismissedUpdateId || it.id == requestedUpdateId }
    val config by service.models.collectAsStateWithLifecycle(ModelConfiguration())
    val appGuide by service.appGuide.collectAsStateWithLifecycle(AppGuideState(AppGuideStatus.Unknown, ProbeStatus.Unknown))
    val commands by service.commandNames.collectAsStateWithLifecycle(emptyMap())
    val stateHolder = rememberSaveableStateHolder()
    var destination by rememberSaveable(stateSaver = Destination.Saver) { mutableStateOf(Destination()) }
    var qqRulesEntry by remember { mutableIntStateOf(0) }
    var dockConfigurationCategory by rememberSaveable { mutableStateOf(ConfigurationCategory.Models) }
    var faqConfigurationCategory by rememberSaveable { mutableStateOf(ConfigurationCategory.Models) }
    var dockPluginTab by rememberSaveable { mutableStateOf(PluginTab.Discover) }
    var faqPluginTab by rememberSaveable { mutableStateOf(PluginTab.Installed) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var personaForm by remember { mutableStateOf<PersonaCard?>(null) }
    var deletePersona by remember { mutableStateOf<PersonaCard?>(null) }
    val active = personas.firstOrNull { it.id == main?.personaId }
    val currentPersonas by rememberUpdatedState(personas)
    val currentActivePersona by rememberUpdatedState(active)
    val activeBackgroundPort = backgroundSettingsPort ?: rememberBackgroundSettingsPort()
    val mediaRefreshScope = rememberCoroutineScope()
    // The two screens overlap during navigation. Only their active lifecycle collectors
    // keep the grant snapshot alive, and the last unsubscribe drops the replay.
    val visibleMediaSpace = remember(service) {
        service.mediaSpace.stateIn(
            mediaRefreshScope,
            SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
            initialValue = null,
        )
    }
    LifecycleResumeEffect(service) {
        val refresh = mediaRefreshScope.launch { service.refreshMediaSpace() }
        onPauseOrDispose { refresh.cancel() }
    }
    var backgroundSummarySnapshot by remember(activeBackgroundPort) {
        mutableStateOf(activeBackgroundPort.refresh())
    }
    LaunchedEffect(activeBackgroundPort, destination.key) {
        if (destination.page == Page.Settings) {
            backgroundSummarySnapshot = activeBackgroundPort.refresh()
        }
    }
    LifecycleResumeEffect(activeBackgroundPort, destination.page) {
        if (destination.page == Page.Settings) {
            backgroundSummarySnapshot = activeBackgroundPort.refresh()
        }
        onPauseOrDispose {}
    }
    val latestLaunchBackgroundPermission by rememberUpdatedState(onLaunchBackgroundPermission)
    val latestLaunchBackgroundSettingsIntent by rememberUpdatedState(onLaunchBackgroundSettingsIntent)
    val diagnosticRepairRefreshRef = remember { mutableStateOf<(() -> Unit)?>(null) }
    val diagnosticPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        diagnosticRepairRefreshRef.value?.invoke()
    }
    val diagnosticSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        diagnosticRepairRefreshRef.value?.invoke()
    }
    var systemAnimatorsEnabled by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    LifecycleStartEffect(Unit) {
        systemAnimatorsEnabled = ValueAnimator.areAnimatorsEnabled()
        onStopOrDispose {}
    }
    val reducedMotion = motionMode == MotionMode.REDUCED || !systemAnimatorsEnabled

    fun navigate(next: Destination, returning: Boolean = false, container: Boolean = false) {
        if (destination.page == Page.AppSetup && next.page != Page.AppSetup &&
            next.page != Page.BackgroundSettings
        ) {
            stateHolder.removeState(destination.key)
        }
        if (destination.key != next.key) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
        val kind = resolveNavTransitionKind(destination, next, returning = returning, container = container)
        destination = next.copy(transition = kind)
    }
    val back = {
        if (destination.page != Page.Community || !model.communityTypeSave.saving) {
            navigate(destination.back(), returning = true)
        }
    }
    val canNavigateBack = destination.page != Page.Gallery || destination.backPages.isNotEmpty()
    val backGesture = rememberPageBackGesture(canNavigateBack, reducedMotion) { back() }

    val visibleChatId = destination.displayedChatId
    val viewedAnchor = destination.anchorMessageId
    val viewedLock = remember { Mutex() }
    var anchorAvailable by remember(visibleChatId, viewedAnchor, destination.anchorRecordId) { mutableStateOf<Boolean?>(null) }
    LifecycleStartEffect(Triple(visibleChatId, viewedAnchor, destination.anchorRecordId)) {
        val job = mediaRefreshScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                viewedLock.withLock {
                    if (visibleChatId != null && viewedAnchor != null) {
                        anchorAvailable = service.setViewedConversationAtMessage(visibleChatId, viewedAnchor)
                    } else {
                        service.setViewedConversation(visibleChatId)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (viewedAnchor != null) anchorAvailable = false
            }
        }
        onStopOrDispose {
            job.cancel()
            anchorAvailable = null
            model.perform { viewedLock.withLock { service.setViewedConversation(null) } }
        }
    }

    val pendingNotification by key(pendingNotificationRoute) {
        remember { pendingNotificationRoute ?: NoPendingNotificationRoute }
            .collectAsStateWithLifecycle()
    }
    val currentOnConsumeNotificationRoute by rememberUpdatedState(onConsumeNotificationRoute)
    val currentMainId by rememberUpdatedState(mainId)
    LaunchedEffect(service, pendingNotificationRoute, pendingNotification?.requestId) {
        val request = pendingNotification ?: return@LaunchedEffect
        val resolvedOwnerId = try {
            service.resolveSessionOwner(request.destination.sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@LaunchedEffect
        }
        val activeMainId = if (resolvedOwnerId != null) {
            currentMainId ?: try {
                service.mainSession.firstOrNull()?.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        currentCoroutineContext().ensureActive()
        val route = currentOnConsumeNotificationRoute(request.requestId, resolvedOwnerId)
            ?.takeIf {
                it.requestId == request.requestId &&
                    it.sessionId == request.destination.sessionId &&
                    it.ownerId.isNotBlank()
            }
            ?: return@LaunchedEffect
        personaForm = null
        deletePersona = null
        updateSheetOpen = false
        val target = resolveNotificationNavigationTarget(
            current = destination,
            route = route,
            mainSessionId = activeMainId,
        )
        if (target != null) {
            navigate(target)
        }
    }
    LaunchedEffect(mainId, destination.page, destination.sessionId) {
        if (mainId != null && destination.page == Page.Chat && destination.sessionId == mainId) {
            destination = Destination(
                page = Page.Chat,
                mainId = mainId,
                transition = destination.transition,
                backPages = destination.backPages,
                anchorMessageId = destination.anchorMessageId,
                anchorRecordId = destination.anchorRecordId,
            )
        }
    }

    val dockDestinations = remember(pluginManagement?.hasAvailableUpdates, availableUpdate != null) {
        val hasPluginUpdates = pluginManagement?.hasAvailableUpdates == true
        val hasAppUpdate = availableUpdate != null
        RootPages.map { page ->
            when (page) {
                Page.Plugins -> DockDestination(
                    page.title,
                    page.icon,
                    badgeDot = hasPluginUpdates,
                    badgeDotDescription = if (hasPluginUpdates) R.string.elym_plugin_update_badge else null,
                )
                Page.Settings -> DockDestination(
                    page.title,
                    page.icon,
                    badgeDot = hasAppUpdate,
                    badgeDotDescription = if (hasAppUpdate) R.string.elym_update_badge else null,
                )
                else -> DockDestination(page.title, page.icon)
            }
        }
    }

    ElymBotTheme(dark = darkTheme, reducedMotion = reducedMotion) {
        CompositionLocalProvider(
            LocalDynamicPlatformNames provides dynamicPlatformNames,
            LocalCommunityAccounts provides communities,
            LocalGenericAccounts provides pages.generic,
        ) {
        val pageBackground = pageBackgroundBrush()
        val imeVisible = WindowInsets.isImeVisible
        val density = LocalDensity.current
        Box(
            Modifier.fillMaxSize()
                .background(pageBackground)
                .safeDrawingPadding(),
        ) {
            AnimatedContent(
                targetState = destination,
                modifier = backGesture.pageModifier(reducedMotion),
                contentKey = { it.key },
                label = "Page navigation",
                transitionSpec = {
                    if (initialState.page == Page.MaterialSpace || targetState.page == Page.MaterialSpace) {
                        materialPageTransition(targetState.transition, reducedMotion)
                    } else {
                        pageTransition(targetState.transition, reducedMotion, density)
                    }
                },
            ) { screen ->
                val current = screen.key == destination.key
                val bodyMotion = Modifier
                val backFromScreen = { if (destination.key == screen.key) back() }
                val persona = if (screen.sessionId == null && screen.page == Page.Chat) active
                    else personas.firstOrNull { it.id == screen.ownerId }
                val footerClearance = if (screen.depth == 0 && !imeVisible) {
                    FloatingNavigationClearance
                } else 0.dp
                Box(Modifier.fillMaxSize().background(pageBackground)) {
                    CompositionLocalProvider(LocalPageBodyMotion provides bodyMotion) {
                        when (screen.page) {
                            Page.Gallery -> stateHolder.SaveableStateProvider(screen.key) {
                                GalleryPage(
                                    model, personas, personaTags, main?.personaId, main?.unread == true, current, footerClearance,
                                    { if (current) personaForm = PersonaCard() },
                                    setupGuide = if (appGuide.status == AppGuideStatus.NeedsSetup) {
                                        {
                                            AppSetupBanner(
                                                onOpen = { if (current) navigate(Destination(Page.AppSetup)) },
                                                onSkip = { if (current) model.perform { service.skipAppGuide() } },
                                            )
                                        }
                                    } else null,
                                ) { selected ->
                                    val target = main
                                    if (current && target != null) {
                                        if (selected.id == target.personaId) {
                                            navigate(Destination(Page.Chat, mainId = target.id), container = true)
                                        } else {
                                            navigate(Destination(Page.Sessions, ownerId = selected.id), container = true)
                                        }
                                    }
                                }
                            }
                            Page.Models -> stateHolder.SaveableStateProvider(screen.key) {
                                val isSubRoute = screen.backPages.isNotEmpty()
                                ConfigurationPage(
                                    model, config, current, footerClearance,
                                    sessionId = mainId,
                                    installed = pluginManagement?.installed.orEmpty(),
                                    platformConnections = platformState?.takeIf { it.authorized }?.connections.orEmpty(),
                                    onConfigure = { installed ->
                                        if (current && mainId != null) navigate(
                                            Destination(
                                                if (installed.pluginId in communities) Page.Community else Page.PluginConfiguration,
                                                mainId = mainId, pluginId = installed.pluginId,
                                                pluginPublisherId = installed.publisherId, backPages = screen.backPages + Page.Models,
                                            ),
                                        )
                                    },
                                    onPlatformTools = {
                                        if (current && mainId != null && qqConnection != null) navigate(
                                            Destination(
                                                Page.QqRules, mainId = mainId, tools = true, rulesEntry = ++qqRulesEntry,
                                                backPages = screen.backPages + Page.Models,
                                            ),
                                        )
                                    },
                                    category = if (isSubRoute) faqConfigurationCategory else dockConfigurationCategory,
                                    onCategoryChange = { category ->
                                        if (current) {
                                            if (isSubRoute) faqConfigurationCategory = category else dockConfigurationCategory = category
                                        }
                                    },
                                    onBack = backFromScreen.takeIf { isSubRoute },
                                )
                            }
                            Page.Settings -> stateHolder.SaveableStateProvider(screen.key) {
                                val backgroundNeedsAttention = backgroundSummarySnapshot.needsBackgroundSettingsAttention()
                                val backgroundStatusLabel = stringResource(
                                    resolveBackgroundSettingsSummaryStatusRes(backgroundSummarySnapshot),
                                )
                                SettingsPage(
                                    visibleMediaSpace = visibleMediaSpace,
                                    model = model,
                                    names = commands,
                                    current = current,
                                    appearanceMode = appearanceMode,
                                    onAppearanceModeChange = onAppearanceModeChange,
                                    footerClearance = footerClearance,
                                    onTaskCenter = { if (current) navigate(Destination(Page.ScheduledTasks, mainId = mainId, taskOrigin = screen)) },
                                    onAbout = { if (current) navigate(Destination(Page.About)) },
                                    onFaq = { if (current) navigate(Destination(Page.Faq)) },
                                    motionMode = motionMode,
                                    onMotionModeChange = onMotionModeChange,
                                    hasAppUpdate = availableUpdate != null,
                                    onToolPermissions = { if (current) navigate(Destination(Page.ToolPermissions)) },
                                    onCacheSettings = { if (current) navigate(Destination(Page.CacheSettings)) },
                                    onMaterialSpace = { if (current) navigate(Destination(Page.MaterialSpace)) },
                                    onBackgroundSettings = {
                                        if (current) navigate(Destination(Page.BackgroundSettings))
                                    },
                                    backgroundStatusLabel = backgroundStatusLabel,
                                    backgroundNeedsAttention = backgroundNeedsAttention,
                                )
                            }
                            Page.BackgroundSettings -> BackgroundSettingsPage(
                                back = backFromScreen,
                                current = current,
                                port = activeBackgroundPort,
                                onLaunchPermission = onLaunchBackgroundPermission,
                                onLaunchSettingsIntent = onLaunchBackgroundSettingsIntent,
                                shouldRouteNotificationPermissionToSettings = shouldRouteBackgroundPermissionToSettings,
                            )
                            Page.ToolPermissions, Page.BotPermissions, Page.QrBotPermissions, Page.WechatPermissions, Page.QqRules -> stateHolder.SaveableStateProvider(screen.key) {
                                if (screen.page == Page.QqRules && !screen.tools) {
                                    QqRulesScreen(
                                        model, mainId?.takeIf { it == screen.mainId }, qqConnection?.takeIf { mainId == screen.mainId },
                                        current, backFromScreen, accountState = qqAccountState.value.takeIf { mainId == screen.mainId },
                                    )
                                } else {
                                    val valid = screen.page == Page.ToolPermissions || mainId == screen.mainId
                                    ToolPermissionsPage(
                                        remember(service) { service.toolPermissionCatalog },
                                        remember(service) { service.toolPermissions },
                                        service::setToolPermission, backFromScreen,
                                        installed = pluginManagement?.installed?.map { it.pluginId }?.toSet(),
                                        initial = when (screen.page) {
                                            Page.QqRules -> PermissionTarget.Qq
                                            Page.WechatPermissions -> PermissionTarget.Wechat
                                            Page.BotPermissions -> PermissionTarget.Bot
                                            Page.QrBotPermissions -> PermissionTarget.QrBot
                                            else -> null
                                        },
                                        account = qqAccountState.value.takeIf { valid },
                                        model = model, sessionId = mainId, current = current,
                                        qqActive = valid && qqConnection?.enabled == true &&
                                            qqConnection.availability == PlatformAvailability.Active,
                                        qqOnline = valid && qqConnection?.runtime?.phase ==
                                            com.elymbot.core.contract.PlatformRuntimePhase.CONNECTED,
                                        botOnline = valid && botConnection?.enabled == true &&
                                            botConnection.availability == PlatformAvailability.Active &&
                                            botConnection.runtime?.phase == com.elymbot.core.contract.PlatformRuntimePhase.CONNECTED,
                                        qrBotOnline = valid && qrBotConnection?.enabled == true &&
                                            qrBotConnection.availability == PlatformAvailability.Active &&
                                            qrBotConnection.runtime?.phase == com.elymbot.core.contract.PlatformRuntimePhase.CONNECTED,
                                        wechatOnline = valid && wechatConnection?.runtime?.phase ==
                                            com.elymbot.core.contract.PlatformRuntimePhase.CONNECTED,
                                        wechatActive = valid && wechatConnection?.enabled == true &&
                                            wechatConnection.availability == PlatformAvailability.Active,
                                    )
                                }
                            }
                            Page.CacheSettings -> CacheSettingsPage(backFromScreen)
                            Page.MaterialSpace -> stateHolder.SaveableStateProvider(screen.key) {
                                MaterialSpacePage(
                                    visibleMediaSpace = visibleMediaSpace,
                                    model = model,
                                    current = current,
                                    back = backFromScreen,
                                    onOpenSessionMessage = { targetSessionId, messageId, recordId ->
                                        val originKey = screen.key
                                        val ownerId = try {
                                            service.resolveSessionOwner(targetSessionId)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            null
                                        }?.takeIf { it.isNotBlank() }
                                        val activeMainId = currentMainId ?: try {
                                            service.mainSession.firstOrNull()?.id
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            null
                                        }
                                        val isMainSession = activeMainId != null && targetSessionId == activeMainId
                                        val personaExists = if (isMainSession) {
                                            currentActivePersona != null
                                        } else {
                                            ownerId != null && currentPersonas.any { it.id == ownerId }
                                        }
                                        currentCoroutineContext().ensureActive()
                                        if (destination.key != originKey) return@MaterialSpacePage false
                                        if (ownerId != null && personaExists) {
                                            val next = if (isMainSession) {
                                                Destination(
                                                    page = Page.Chat,
                                                    mainId = targetSessionId,
                                                    backPages = listOf(Page.MaterialSpace),
                                                    anchorMessageId = messageId,
                                                    anchorRecordId = recordId,
                                                )
                                            } else {
                                                Destination(
                                                    page = Page.Chat,
                                                    ownerId = ownerId,
                                                    sessionId = targetSessionId,
                                                    backPages = listOf(Page.MaterialSpace),
                                                    anchorMessageId = messageId,
                                                    anchorRecordId = recordId,
                                                )
                                            }
                                            navigate(next)
                                            true
                                        } else {
                                            false
                                        }
                                    },
                                )
                            }
                            Page.About -> AboutPage(
                                backFromScreen, appUpdate,
                                onCheckForUpdate = {
                                    if (current) {
                                        updateSheetOpen = true
                                        model.perform { service.checkForAppUpdate(forceRefresh = true) }
                                    }
                                },
                                onShowUpdate = {
                                    if (current) {
                                        requestedUpdateId = availableUpdate?.id
                                        updateSheetOpen = true
                                    }
                                },
                            )
                            Page.Faq -> stateHolder.SaveableStateProvider(screen.key) {
                                FaqPage(
                                    backFromScreen,
                                    actions = buildMap {
                                        put(FaqAction.Setup, R.string.elym_faq_open_setup)
                                        put(FaqAction.Models, R.string.elym_faq_open_models)
                                        if (pluginManagement != null) put(FaqAction.Plugins, R.string.elym_faq_open_plugins)
                                        if (qqConnection != null) put(FaqAction.Qq, R.string.elym_faq_open_qq)
                                        if (mainId != null && tasksAvailable) put(FaqAction.Tasks, R.string.elym_faq_open_tasks)
                                    },
                                    onAction = { action ->
                                        if (current) {
                                            val faqBack = listOf(Page.Faq)
                                            val page = when (action) {
                                                FaqAction.Setup -> Destination(Page.AppSetup, backPages = faqBack)
                                                FaqAction.Models -> {
                                                    faqConfigurationCategory = ConfigurationCategory.Models
                                                    Destination(Page.Models, backPages = faqBack)
                                                }
                                                FaqAction.Tasks -> mainId?.takeIf { tasksAvailable }?.let {
                                                    Destination(Page.ScheduledTasks, mainId = it, backPages = faqBack)
                                                }
                                                FaqAction.Plugins -> pluginManagement?.let {
                                                    faqPluginTab = PluginTab.Installed
                                                    Destination(Page.Plugins, backPages = faqBack)
                                                }
                                                FaqAction.Qq -> mainId?.takeIf { qqConnection != null }?.let {
                                                    Destination(Page.Qq, mainId = it, backPages = faqBack)
                                                }
                                            }
                                            if (page != null) navigate(page)
                                        }
                                    },
                                    onOpenDiagnostics = {
                                        if (destination.key == screen.key) {
                                            navigate(Destination(Page.Diagnostics, backPages = listOf(Page.Faq)))
                                        }
                                    },
                                )
                            }
                            Page.Diagnostics -> stateHolder.SaveableStateProvider(screen.key) {
                                val activeDiagnosticService = diagnosticService ?: rememberDiagnosticService()
                                var pendingBatteryRepairIntent by remember(screen.key) { mutableStateOf<Intent?>(null) }
                                LaunchedEffect(current) {
                                    if (!current) {
                                        pendingBatteryRepairIntent = null
                                    }
                                }
                                fun launchDiagnosticSettingsIntent(intent: Intent): Boolean = try {
                                    val override = latestLaunchBackgroundSettingsIntent
                                    if (override != null) override(intent)
                                    else diagnosticSettingsLauncher.launch(intent)
                                    true
                                } catch (_: ActivityNotFoundException) {
                                    false
                                } catch (_: SecurityException) {
                                    false
                                } catch (_: IllegalStateException) {
                                    false
                                }
                                SideEffect {
                                    if (current) {
                                        diagnosticRepairRefreshRef.value = {
                                            if (destination.page == Page.Diagnostics) {
                                                model.perform {
                                                    refreshLocalDiagnosticsBestEffort(activeDiagnosticService)
                                                }
                                            }
                                        }
                                    }
                                }
                                DisposableEffect(activeDiagnosticService) {
                                    onDispose {
                                        diagnosticRepairRefreshRef.value = null
                                    }
                                }
                                DiagnosticsPage(
                                    diagnosticService = activeDiagnosticService,
                                    back = backFromScreen,
                                    onRepair = { target ->
                                        if (destination.key != screen.key) return@DiagnosticsPage
                                        when (target) {
                                            is DiagnosticRepairTarget.BackgroundSettings -> {
                                                val launched = when (val result = activeBackgroundPort.resolveAction(target.action)) {
                                                    BackgroundSettingsActionResult.NotNeeded -> {
                                                        model.perform {
                                                            refreshLocalDiagnosticsBestEffort(activeDiagnosticService)
                                                        }
                                                        true
                                                    }
                                                    is BackgroundSettingsActionResult.RequestRuntimePermission -> try {
                                                        val override = latestLaunchBackgroundPermission
                                                        if (override != null) override(result.permission)
                                                        else diagnosticPermissionLauncher.launch(result.permission)
                                                        true
                                                    } catch (_: ActivityNotFoundException) {
                                                        false
                                                    } catch (_: SecurityException) {
                                                        false
                                                    } catch (_: IllegalStateException) {
                                                        false
                                                    }
                                                    is BackgroundSettingsActionResult.OpenSystemSettings -> {
                                                        if (target.action == BackgroundSettingsAction.OPEN_APP_BATTERY) {
                                                            pendingBatteryRepairIntent = result.intent
                                                            true
                                                        } else {
                                                            launchDiagnosticSettingsIntent(result.intent)
                                                        }
                                                    }
                                                    is BackgroundSettingsActionResult.Unavailable -> false
                                                }
                                                if (!launched && destination.key == screen.key) {
                                                    navigate(
                                                        Destination(
                                                            Page.BackgroundSettings,
                                                            backPages = screen.backPages + Page.Diagnostics,
                                                        ),
                                                    )
                                                }
                                            }
                                            DiagnosticRepairTarget.OpenPlatforms -> {
                                                navigate(Destination(Page.Platform))
                                            }
                                            is DiagnosticRepairTarget.OpenSession -> {
                                                val originKey = screen.key
                                                model.perform {
                                                    val ownerId = try {
                                                        service.resolveSessionOwner(target.sessionId)
                                                    } catch (cancelled: CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        null
                                                    }?.takeIf { it.isNotBlank() }
                                                    val activeMainId = currentMainId ?: try {
                                                        service.mainSession.firstOrNull()?.id
                                                    } catch (cancelled: CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        null
                                                    }
                                                    val isMainSession = activeMainId != null && target.sessionId == activeMainId
                                                    val personaExists = if (isMainSession) {
                                                        currentActivePersona != null
                                                    } else {
                                                        ownerId != null && currentPersonas.any { it.id == ownerId }
                                                    }
                                                    currentCoroutineContext().ensureActive()
                                                    if (destination.key != originKey) return@perform
                                                    if (ownerId != null && personaExists) {
                                                        val next = if (isMainSession) {
                                                            Destination(page = Page.Chat, mainId = target.sessionId)
                                                        } else {
                                                            Destination(
                                                                page = Page.Chat,
                                                                ownerId = ownerId,
                                                                sessionId = target.sessionId,
                                                            )
                                                        }
                                                        navigate(next)
                                                    } else {
                                                        refreshLocalDiagnosticsBestEffort(activeDiagnosticService)
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    onConfigureModels = {
                                        if (destination.key == screen.key) {
                                            faqConfigurationCategory = ConfigurationCategory.Models
                                            navigate(
                                                Destination(
                                                    Page.Models,
                                                    backPages = screen.backPages + Page.Diagnostics,
                                                ),
                                            )
                                        }
                                    },
                                    current = current,
                                    platformActions = diagnosticPlatformActions,
                                )
                                if (current && pendingBatteryRepairIntent != null) {
                                    BackgroundSettingsPromptDialog(
                                        kind = BackgroundSettingsPromptKind.BATTERY,
                                        onDismiss = { pendingBatteryRepairIntent = null },
                                        onConfirm = {
                                            val intent = pendingBatteryRepairIntent ?: return@BackgroundSettingsPromptDialog
                                            pendingBatteryRepairIntent = null
                                            if (!launchDiagnosticSettingsIntent(intent) && destination.key == screen.key) {
                                                navigate(
                                                    Destination(
                                                        Page.BackgroundSettings,
                                                        backPages = screen.backPages + Page.Diagnostics,
                                                    ),
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                            Page.AppSetup -> stateHolder.SaveableStateProvider(screen.key) {
                                AppSetupPage(
                                    model, config, personas, appGuide.structuredToolCalls, main != null && active != null,
                                    current, backFromScreen,
                                    onCreatePersona = { if (current) personaForm = PersonaCard() },
                                    onStartChat = {
                                        val id = main?.id
                                        if (current && id != null && appGuide.status == AppGuideStatus.Ready) {
                                            navigate(Destination(Page.Chat, mainId = id))
                                        }
                                    },
                                    onSkip = {
                                        if (current) model.perform {
                                            service.skipAppGuide()
                                            backFromScreen()
                                        }
                                    },
                                    backgroundSettingsPort = activeBackgroundPort,
                                    onOpenBackgroundSettings = {
                                        if (destination.key == screen.key) {
                                            navigate(
                                                Destination(
                                                    Page.BackgroundSettings,
                                                    backPages = screen.backPages + Page.AppSetup,
                                                ),
                                            )
                                        }
                                    },
                                    onLaunchBackgroundPermission = onLaunchBackgroundPermission,
                                    onLaunchBackgroundSettingsIntent = onLaunchBackgroundSettingsIntent,
                                    shouldRouteBackgroundPermissionToSettings = shouldRouteBackgroundPermissionToSettings,
                                )
                            }
                            Page.Plugins -> stateHolder.SaveableStateProvider(screen.key) {
                                val fromFaq = screen.backPages.lastOrNull() == Page.Faq
                                var centerTab by rememberSaveable { mutableStateOf(PluginTab.Discover) }
                                PluginsPage(
                                    model, pluginManagement, current, footerClearance,
                                    platformConnections = platformState?.takeIf { it.authorized }?.connections.orEmpty(),
                                    sessionId = mainId,
                                    tab = if (screen.taskOrigin != null) centerTab else if (fromFaq) faqPluginTab else dockPluginTab,
                                    onTabChange = { tab ->
                                        if (current) {
                                            if (screen.taskOrigin != null) centerTab = tab else if (fromFaq) faqPluginTab = tab else dockPluginTab = tab
                                        }
                                    },
                                    onBack = backFromScreen.takeIf { fromFaq || screen.taskOrigin != null },
                                    onOpenPlugin = { id, publisherId ->
                                        if (current) {
                                            navigate(
                                                Destination(
                                                    Page.PluginDetail,
                                                    pluginId = id,
                                                    pluginPublisherId = publisherId,
                                                    taskOrigin = screen.taskOrigin,
                                                    backPages = screen.backPages,
                                                ),
                                            )
                                        }
                                    },
                                )
                            }
                            Page.Community -> CommunityPlatformPage(
                                service, screen.mainId, screen.pluginId?.let(communities::get)?.takeIf {
                                    mainId == screen.mainId && (screen.pluginPublisherId == null ||
                                        pluginManagement?.installed?.any { plugin ->
                                            plugin.pluginId == screen.pluginId && plugin.publisherId == screen.pluginPublisherId &&
                                                plugin.enabled && !plugin.cleanupPending && plugin.availability == PluginRuntimeAvailability.Active
                                        } == true)
                                }, current, openTaskCenter = { daily ->
                                    if (current) navigate(Destination(Page.ScheduledTasks, mainId = screen.mainId,
                                        taskOrigin = screen, dailyBrowsing = daily))
                                }, back = backFromScreen,
                            )
                            Page.PluginConfiguration -> screen.pluginId?.let { id ->
                                val installed = pluginManagement?.installed?.singleOrNull {
                                    it.pluginId == id && it.publisherId == screen.pluginPublisherId &&
                                        it.enabled && it.availability == PluginRuntimeAvailability.Active && !it.cleanupPending
                                }
                                PluginConfigurationPage(
                                    model, id, mainId?.takeIf { it == screen.mainId && installed != null }, current, backFromScreen,
                                )
                            }
                            Page.PluginDetail -> screen.pluginId?.let { id ->
                                PluginDetailPage(
                                    sessionId = mainId,
                                    model = model,
                                    pluginId = id,
                                    publisherId = screen.pluginPublisherId,
                                    state = pluginManagement,
                                    current = current,
                                    onBack = backFromScreen,
                                    onConfigure = {
                                        if (current && mainId != null) navigate(
                                            screen.copy(
                                                page = if (id in communities) Page.Community else Page.PluginConfiguration, mainId = mainId,
                                                backPages = screen.backPages + Page.PluginDetail,
                                            ),
                                        )
                                    },
                                    onOpenBot = mainId?.takeIf { botConnection != null }?.let { sessionId ->
                                        {
                                            if (current) navigate(screen.copy(page = Page.Bot, mainId = sessionId,
                                                backPages = screen.backPages + Page.PluginDetail))
                                        }
                                    },
                                    onOpenQrBot = mainId?.takeIf { qrBotConnection != null }?.let { sessionId ->
                                        {
                                            if (current) navigate(screen.copy(page = Page.QrBot, mainId = sessionId,
                                                backPages = screen.backPages + Page.PluginDetail))
                                        }
                                    },
                                    onOpenWechat = mainId?.takeIf { wechatConnection != null }?.let { sessionId ->
                                        {
                                            if (current) navigate(screen.copy(page = Page.Wechat, mainId = sessionId,
                                                backPages = screen.backPages + Page.PluginDetail))
                                        }
                                    },
                                    onOpenQq = mainId?.takeIf { qqConnection != null }?.let { sessionId ->
                                        { if (current) navigate(Destination(Page.Qq, mainId = sessionId, backPages = listOf(Page.Plugins))) }
                                    },
                                    onOpenTasks = mainId?.takeIf { tasksAvailable }?.let { sessionId ->
                                        { if (current) navigate(Destination(Page.ScheduledTasks, mainId = sessionId, backPages = listOf(Page.Plugins))) }
                                    },
                                )
                            }
                            Page.Platform -> stateHolder.SaveableStateProvider(screen.key) {
                                PlatformPage(
                                    state = platformState,
                                    current = current,
                                    footerClearance = footerClearance,
                                    onBot = mainId?.takeIf { botConnection != null }?.let { sessionId ->
                                        { if (current) navigate(Destination(Page.Bot, mainId = sessionId)) }
                                    },
                                    onCommunity = { id ->
                                        if (current && mainId != null && id in communities) {
                                            navigate(Destination(Page.Community, mainId = mainId, pluginId = id))
                                        }
                                    },
                                    onQrBot = mainId?.takeIf { qrBotConnection != null }?.let { sessionId ->
                                        { if (current) navigate(Destination(Page.QrBot, mainId = sessionId, pluginId = QrBotPluginId)) }
                                    },
                                    onWechat = mainId?.takeIf { wechatConnection != null }?.let { sessionId ->
                                        { if (current) navigate(Destination(Page.Wechat, mainId = sessionId)) }
                                    },
                                    onQq = { if (current && mainId != null && qqConnection != null) navigate(Destination(Page.Qq, mainId = mainId)) },
                                    onPlugins = if (pluginManagement != null) ({ if (current) navigate(Destination(Page.Plugins)) }) else null,
                                    onActivatePersona = if (platformInstalledWithoutMain) {
                                        { if (current) navigate(Destination(Page.Gallery)) }
                                    } else null,
                                    model = model,
                                    sessionId = mainId,
                                    selectedLaunchIds = selectedLaunchPlatformIds,
                                    qqAccount = qqAccountState.value,
                                )
                            }
                            Page.Qq -> QqPlatformPage(
                                model, mainId?.takeIf { it == screen.mainId }, qqConnection?.takeIf { mainId == screen.mainId },
                                current, backFromScreen,
                                onPlugins = if (pluginManagement != null) ({
                                    if (current) {
                                        dockPluginTab = PluginTab.Installed
                                        navigate(Destination(Page.Plugins))
                                    }
                                }) else null,
                                policyState = qqPolicyState.value.takeIf { mainId == screen.mainId },
                                onEditRules = { tools ->
                                    if (current) {
                                        qqRulesEntry += 1
                                        navigate(screen.copy(page = Page.QqRules, rulesEntry = qqRulesEntry, tools = tools))
                                    }
                                },
                                accountState = qqAccountState.value.takeIf { mainId == screen.mainId },
                            )
                            Page.Bot -> BotPlatformPage(
                                model, mainId?.takeIf { it == screen.mainId }, botConnection?.takeIf { mainId == screen.mainId },
                                current, backFromScreen,
                                onPermissions = { if (current) navigate(screen.copy(page = Page.BotPermissions)) },
                            )
                            Page.QrBot -> QrBotPlatformPage(
                                model = model,
                                sessionId = mainId?.takeIf { it == screen.mainId },
                                connection = qrBotConnection?.takeIf { mainId == screen.mainId },
                                current = current,
                                back = backFromScreen,
                                onPermissions = { if (current) navigate(screen.copy(page = Page.QrBotPermissions)) },
                                pluginId = screen.pluginId ?: QrBotPluginId,
                            )
                            Page.Wechat -> WechatPlatformPage(
                                model, mainId?.takeIf { it == screen.mainId }, wechatConnection?.takeIf { mainId == screen.mainId },
                                current, backFromScreen,
                                onPermissions = { if (current) navigate(screen.copy(page = Page.WechatPermissions)) },
                            )
                            Page.ScheduledTasks -> {
                                val id = screen.mainId.orEmpty()
                                stateHolder.SaveableStateProvider(screen.key) {
                                    ScheduledTasksPage(
                                        model = model,
                                        sessionId = id,
                                        owner = active?.name.orEmpty(),
                                        current = current,
                                        available = id == mainId && tasksAvailable,
                                        back = backFromScreen,
                                        center = screen.taskOrigin != null,
                                        platformId = screen.taskOrigin?.pluginId,
                                        daily = screen.dailyBrowsing,
                                        onMarket = { if (current) navigate(Destination(Page.Plugins, taskOrigin = screen)) },
                                        onPermissions = { if (current) navigate(Destination(Page.ToolPermissions, taskOrigin = screen)) },
                                        onOpenTask = { taskId ->
                                            if (destination.key == screen.key) {
                                                navigate(screen.copy(page = Page.ScheduledTaskDetail, taskId = taskId))
                                            }
                                        },
                                    )
                                }
                            }
                            Page.ScheduledTaskDetail -> screen.mainId?.let { id ->
                                screen.taskId?.let { taskId ->
                                    ScheduledTaskDetailPage(
                                        model = model,
                                        sessionId = id,
                                        taskId = taskId,
                                        current = current,
                                        available = id == mainId && tasksAvailable,
                                        back = backFromScreen,
                                    )
                                }
                            }
                            Page.Sessions -> if (persona != null) SessionsPage(
                                model, persona, backFromScreen, current, managePersona = screen.mainId == null,
                                onEditPersona = { if (current) personaForm = persona },
                                onDeletePersona = { if (current) deletePersona = persona },
                            ) { id, title ->
                                if (destination.key == screen.key) navigate(screen.copy(page = Page.Chat, sessionId = id, title = title))
                            }
                            Page.Chat -> screen.displayedChatId?.let { id ->
                                if (persona != null) stateHolder.SaveableStateProvider(id) {
                                    ChatPage(
                                        model, persona, id, screen.title, screen.sessionId == null, personas, backFromScreen, current,
                                        onSessions = { ownerId -> if (current) navigate(screen.copy(page = Page.Sessions, ownerId = ownerId)) },
                                        onEdit = { if (current) personaForm = persona },
                                        onDelete = { if (current) deletePersona = persona },
                                        onRename = { if (destination.key == screen.key) destination = screen.copy(title = it) },
                                        onReadingPermissions = { if (current) navigate(Destination(Page.ToolPermissions, taskOrigin = screen)) },
                                        onTaskCenter = if (screen.sessionId == null && id == mainId) {
                                            { if (current) navigate(Destination(Page.ScheduledTasks, mainId = id, taskOrigin = screen)) }
                                        } else null,
                                        onOpenTasks = if (screen.sessionId == null && id == mainId && tasksAvailable) {
                                            { if (current) navigate(Destination(Page.ScheduledTasks, mainId = id)) }
                                        } else null,
                                        anchorMessageId = screen.anchorMessageId,
                                        anchorRecordId = screen.anchorRecordId,
                                        anchorAvailable = if (current) anchorAvailable else null,
                                        onClearAnchor = {
                                            if (current && destination.key == screen.key) {
                                                destination = destination.copy(anchorMessageId = null, anchorRecordId = null)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            PageBackIndicator(backGesture, reducedMotion)

            var selectedRoot by remember {
                mutableStateOf(
                    destination.page.takeIf { destination.depth == 0 } ?: when (destination.page) {
                        Page.ToolPermissions, Page.CacheSettings, Page.MaterialSpace, Page.About, Page.Faq, Page.Diagnostics -> Page.Settings
                        Page.BackgroundSettings -> when (destination.backPages.firstOrNull()) {
                            Page.AppSetup -> Page.Gallery
                            else -> Page.Settings
                        }
                        Page.Models -> if (destination.backPages.isEmpty()) Page.Models else Page.Settings
                        Page.Plugins -> if (destination.backPages.isEmpty()) Page.Plugins else Page.Settings
                        Page.PluginDetail -> if (destination.backPages.isEmpty()) Page.Plugins else Page.Settings
                        Page.Community, Page.PluginConfiguration -> when (destination.backPages.firstOrNull()) {
                            null -> if (destination.page == Page.Community) Page.Platform else Page.Settings
                            Page.Models -> Page.Models
                            Page.PluginDetail -> Page.Plugins
                            else -> Page.Settings
                        }
                        Page.Bot, Page.BotPermissions, Page.QrBot, Page.QrBotPermissions, Page.Wechat, Page.WechatPermissions, Page.Qq, Page.QqRules -> when (destination.backPages.firstOrNull()) {
                            null -> Page.Platform
                            Page.Models -> Page.Models
                            Page.Plugins, Page.PluginDetail -> Page.Plugins
                            else -> Page.Settings
                        }
                        Page.AppSetup -> destination.backPages.lastOrNull()?.let { Page.Settings } ?: Page.Gallery
                        Page.ScheduledTasks, Page.ScheduledTaskDetail -> when (destination.backPages.firstOrNull()) {
                            Page.Faq -> Page.Settings
                            Page.Plugins -> Page.Plugins
                            else -> Page.Gallery
                        }
                        else -> Page.Gallery
                    },
                )
            }
            SideEffect { if (destination.depth == 0) selectedRoot = destination.page }
            AnimatedVisibility(
                visible = destination.depth == 0 && !imeVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = if (reducedMotion) EnterTransition.None else {
                    slideInVertically(tween(ElymBotMotion.DockVisibilityMillis, easing = ElymBotMotion.SpringSpatialEasing)) {
                        it + with(density) { 26.dp.roundToPx() }
                    } + scaleIn(tween(ElymBotMotion.DockVisibilityMillis, easing = ElymBotMotion.SpringSpatialEasing), initialScale = 0.93f) +
                        fadeIn(tween(340, easing = ElymBotMotion.EaseEffects))
                },
                exit = if (reducedMotion) ExitTransition.None else {
                    slideOutVertically(tween(260, easing = ElymBotMotion.SmoothExitEasing)) {
                        it + with(density) { 26.dp.roundToPx() }
                    } + scaleOut(tween(260, easing = ElymBotMotion.SmoothExitEasing), targetScale = 0.93f) +
                        fadeOut(tween(200, easing = ElymBotMotion.SmoothExitEasing))
                },
                label = "Root navigation",
            ) {
                val selected = if (destination.depth == 0) destination.page else selectedRoot
                FloatingNavigationDock(dockDestinations, RootPages.indexOf(selected), onSelect = { index ->
                    if (destination.depth == 0) navigate(Destination(RootPages[index]))
                })
            }
        }
        personaForm?.let { existing ->
            PersonaForm(existing, personaTags, existing.id == main?.personaId, { personaForm = null }) { edited, makeGlobal ->
                model.perform {
                    service.savePersona(edited, makeGlobal, createMissingTags = false)
                    personaForm = null
                }
            }
        }
        deletePersona?.let { target ->
            val sessions by remember(target.id) { service.sessions(target.id) }.collectAsStateWithLifecycle(emptyList())
            val hasSessions = sessions.isNotEmpty()
            val dismiss = { deletePersona = null }
            Sheet(stringResource(if (hasSessions) R.string.elym_owned_sessions else R.string.elym_delete_persona), dismiss) {
                Text(if (hasSessions) stringResource(R.string.elym_persona_has_sessions) else stringResource(R.string.elym_confirm_persona, target.name))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasSessions) Action(stringResource(R.string.elym_view_sessions), { dismiss(); navigate(destination.copy(page = Page.Sessions, ownerId = target.id)) }, primary = true)
                    else Action(stringResource(R.string.elym_delete_persona), {
                        model.perform { service.deletePersona(target.id); dismiss(); navigate(Destination()) }
                    }, danger = true)
                    Action(stringResource(R.string.elym_cancel), dismiss)
                }
            }
        }
        model.issue?.let { issue ->
            ElymDialog(
                onDismissRequest = model::clearIssue,
                message = stringResource(issueLabel(issue)),
                confirmLabel = stringResource(R.string.elym_close),
                onConfirm = model::clearIssue,
            )
        }
        AppUpdatePrompt(
            model = model,
            update = appUpdate,
            candidate = visibleUpdate,
            manualOpen = updateSheetOpen,
            onCheckAgain = { model.perform { service.checkForAppUpdate(forceRefresh = true) } },
            onDismiss = {
                dismissedUpdateId = (visibleUpdate ?: availableUpdate)?.id
                requestedUpdateId = null
                updateSheetOpen = false
            },
        )
        }
    }
}

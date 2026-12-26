package com.elymbot.android.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationTransitionTest {
    private val saverScope = SaverScope { true }

    @Test
    fun materialSlideReversesForBackAndEarlierTabsOnly() {
        assertEquals(1, materialSlideDirection(NavTransitionKind.Forward, reverseTab = true))
        assertEquals(-1, materialSlideDirection(NavTransitionKind.Back, reverseTab = false))
        assertEquals(1, materialSlideDirection(NavTransitionKind.Tab, reverseTab = false))
        assertEquals(-1, materialSlideDirection(NavTransitionKind.Tab, reverseTab = true))
    }

    @Test
    fun materialSpaceUsesStackDepthForNestedPagesAndHomeTabs() {
        assertEquals(NavTransitionKind.Tab, materialTransitionKind(0, 0))
        assertEquals(NavTransitionKind.Forward, materialTransitionKind(0, 1))
        assertEquals(NavTransitionKind.Forward, materialTransitionKind(2, 3))
        assertEquals(NavTransitionKind.Back, materialTransitionKind(3, 2))
        assertEquals(NavTransitionKind.Back, materialTransitionKind(2, 0))
    }

    @Test
    fun scheduledTaskListAndDetailUseForwardAndBackTransitionsAndPreserveBackStack() {
        val chat = Destination(Page.Chat, mainId = "main-1")
        val taskList = Destination(Page.ScheduledTasks, mainId = "main-1")
        val taskDetail = taskList.copy(page = Page.ScheduledTaskDetail, taskId = "task-42")

        assertEquals(1, chat.depth)
        assertEquals(2, taskList.depth)
        assertEquals(3, taskDetail.depth)

        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(chat, taskList))
        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(taskList, taskDetail))
        assertEquals(taskList, taskDetail.back())
        assertEquals(NavTransitionKind.Back, resolveNavTransitionKind(taskDetail, taskDetail.back(), returning = true))
        assertEquals(chat, taskList.back())
        assertEquals(NavTransitionKind.Back, resolveNavTransitionKind(taskList, taskList.back(), returning = true))

        val faqTaskList = Destination(Page.ScheduledTasks, mainId = "main-1", backPages = listOf(Page.Faq))
        val faqTaskDetail = faqTaskList.copy(page = Page.ScheduledTaskDetail, taskId = "task-99")
        assertEquals(3, faqTaskList.depth)
        assertEquals(4, faqTaskDetail.depth)
        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(faqTaskList, faqTaskDetail))
        assertEquals(faqTaskList, faqTaskDetail.back())
        assertEquals(Destination(Page.Faq), faqTaskList.back())
    }

    @Test
    fun faqSubRoutesAndSetupStartChatUseForwardTransitionsInsteadOfBack() {
        val faq = Destination(Page.Faq)
        val faqModels = Destination(Page.Models, backPages = listOf(Page.Faq))
        val faqPlugins = Destination(Page.Plugins, backPages = listOf(Page.Faq))
        val faqPluginDetail = Destination(Page.PluginDetail, pluginId = "qq", pluginPublisherId = "elymbot", backPages = listOf(Page.Faq))
        val faqSetup = Destination(Page.AppSetup, backPages = listOf(Page.Faq))
        val mainChat = Destination(Page.Chat, mainId = "main-1")

        assertEquals(2, faqModels.depth)
        assertEquals(2, faqPlugins.depth)
        assertEquals(3, faqPluginDetail.depth)

        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(faq, faqModels))
        assertEquals(NavTransitionKind.Back, resolveNavTransitionKind(faqModels, faqModels.back(), returning = true))
        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(faq, faqPlugins))
        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(faqPlugins, faqPluginDetail))
        assertEquals(faqPlugins, faqPluginDetail.back())
        assertEquals(NavTransitionKind.Back, resolveNavTransitionKind(faqPluginDetail, faqPluginDetail.back(), returning = true))
        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(faqSetup, mainChat))
    }

    @Test
    fun rootTabAndContainerAndReturnToRootTransitionsMatchExpectedKinds() {
        val gallery = Destination(Page.Gallery)
        val settings = Destination(Page.Settings)
        val chat = Destination(Page.Chat, mainId = "main-1")

        assertEquals(0, gallery.depth)
        assertEquals(0, settings.depth)
        assertEquals(NavTransitionKind.Tab, resolveNavTransitionKind(gallery, settings))
        assertEquals(NavTransitionKind.Container, resolveNavTransitionKind(gallery, chat, container = true))
        assertEquals(NavTransitionKind.Back, resolveNavTransitionKind(chat, gallery))
    }

    @Test
    fun destinationSaverRoundTripsScheduledTaskDetailAndPluginDetail() {
        val taskDetail = Destination(
            page = Page.ScheduledTaskDetail,
            mainId = "main-1",
            taskId = "task-42",
            backPages = listOf(Page.Plugins),
        )
        val savedTask = with(Destination.Saver) { saverScope.save(taskDetail) }
        val restoredTask = Destination.Saver.restore(checkNotNull(savedTask))
        assertEquals(taskDetail, restoredTask)

        val pluginDetail = Destination(
            page = Page.PluginDetail,
            pluginId = "qq",
            pluginPublisherId = "elymbot",
            backPages = listOf(Page.Faq),
        )
        val savedPlugin = with(Destination.Saver) { saverScope.save(pluginDetail) }
        val restoredPlugin = Destination.Saver.restore(checkNotNull(savedPlugin))
        assertEquals(pluginDetail, restoredPlugin)
    }

    @Test
    fun toolRoutesRestoreTheOriginalEntryAndPlatformPermissionMode() {
        val detail = Destination(Page.PluginDetail, pluginId = "fixture", pluginPublisherId = "publisher", backPages = listOf(Page.Faq))
        val config = detail.copy(page = Page.PluginConfiguration, mainId = "main", backPages = detail.backPages + Page.PluginDetail)
        val tools = Destination(Page.QqRules, mainId = "main", tools = true, backPages = listOf(Page.Models))
        val advanced = tools.copy(backPages = listOf(Page.ToolPermissions))
        for ((page, parent) in listOf(config to detail, tools to Destination(Page.Models), advanced to Destination(Page.ToolPermissions))) {
            val saved = with(Destination.Saver) { saverScope.save(page) }
            val restored = checkNotNull(Destination.Saver.restore(checkNotNull(saved)))
            assertEquals(page, restored)
            assertEquals(parent, restored.back())
            assertEquals(parent.depth + 1, restored.depth)
        }
    }
}

package com.elymbot.android.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TaskCenterNavigationTest {
    private fun restore(page: Destination): Destination {
        val scope = SaverScope { true }
        val saved = with(Destination.Saver) { scope.save(page) }
        return checkNotNull(Destination.Saver.restore(checkNotNull(saved)))
    }

    @Test
    fun detailAndInstallationReturnThroughCenterToOriginalPage() {
        val origins = listOf(
            Destination(Page.Settings),
            Destination(Page.Chat, mainId = "main", anchorMessageId = "message", anchorRecordId = "record"),
            Destination(Page.Community, mainId = "main", pluginId = "community",
                pluginPublisherId = "publisher", backPages = listOf(Page.PluginDetail)),
        )
        for (origin in origins) {
            val center = Destination(Page.ScheduledTasks, mainId = "main", taskOrigin = origin)
            assertEquals(origin.depth + 1, center.depth)
            assertEquals(origin, restore(center).back())
            val detail = center.copy(page = Page.ScheduledTaskDetail, taskId = "task")
            assertEquals(center, restore(detail).back())
            assertEquals(center, restore(Destination(Page.ToolPermissions, taskOrigin = center)).back())
            val plugin = Destination(Page.PluginDetail, pluginId = "tasks", pluginPublisherId = "publisher", taskOrigin = center)
            assertEquals(center, restore(plugin).back().back())
            assertNotEquals(center.key, center.copy(dailyBrowsing = true).key)
            assertEquals(center.copy(dailyBrowsing = true), restore(detail.copy(dailyBrowsing = true)).back())
        }
    }

    @Test
    fun legacyTasksKeepTheirOwnListAndBackPaths() {
        val taskList = Destination(Page.ScheduledTasks, mainId = "main")
        assertEquals(Destination(Page.Chat, mainId = "main"), restore(taskList).back())
        for (page in listOf(Page.Faq, Page.Plugins, Page.Platform)) {
            val legacy = taskList.copy(backPages = listOf(page))
            assertEquals(Destination(page), restore(legacy.copy(page = Page.ScheduledTaskDetail, taskId = "id")).back().back())
        }
    }
}

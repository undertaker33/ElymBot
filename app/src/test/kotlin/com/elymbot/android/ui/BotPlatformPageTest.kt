package com.elymbot.android.ui

import com.elymbot.android.session.PlatformGroupTrigger.*
import org.junit.Assert.assertEquals
import org.junit.Test

class BotPlatformPageTest {
    @Test
    fun allVisibleIsExclusiveAndDirectedTriggersCanBeCombined() {
        val original = setOf(MENTION, COMMAND)
        assertEquals(setOf(ALL), original.selectTrigger(ALL))
        assertEquals(setOf(REPLY), setOf(ALL).selectTrigger(REPLY))
        assertEquals(setOf(MENTION, COMMAND, REPLY), original.selectTrigger(REPLY))
        assertEquals(setOf(COMMAND), original.selectTrigger(MENTION))
    }
}

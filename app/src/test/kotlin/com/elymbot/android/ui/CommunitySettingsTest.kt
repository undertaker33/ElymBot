package com.elymbot.android.ui

import com.elymbot.android.R
import com.elymbot.android.session.PlatformHostingMode
import com.elymbot.android.session.communityAutomaticEnabled
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunitySettingsTest {
    @Test
    fun directBindingAndReplacementDoNotRequireObservedCandidates() {
        assertEquals("peer-1", communityOwnerTarget(" peer-1 ", "me", null, emptyList()))
        assertEquals("new_2", communityOwnerTarget("new_2", "me", "previous", emptyList()))
        for (id in listOf("me", "previous", "id/path", "a".repeat(81), "")) {
            assertNull(communityOwnerTarget(id, "me", "previous", emptyList()))
        }
        val group = PlatformDirectoryEntry("group", PlatformDirectoryKind.GROUP, "Group")
        val child = PlatformDirectoryEntry("child", PlatformDirectoryKind.USER, "Child", parentId = "group")
        val directory = listOf(group, child, group.copy(kind = PlatformDirectoryKind.USER))
        assertNull(communityOwnerTarget("group", "me", null, directory))
        assertNull(communityOwnerTarget("child", "me", null, directory))
        assertTrue(communityCandidates(directory, "me").isEmpty())
    }

    @Test
    fun ownerCandidatesExcludeSelfGroupsBlankAndRepeatedEntries() {
        val user = PlatformDirectoryEntry("peer", PlatformDirectoryKind.USER, "Peer")
        val directory = listOf(
            user, user.copy(title = "Updated"), user.copy(id = "me"), user.copy(id = ""),
            user.copy(id = "group", kind = PlatformDirectoryKind.GROUP), user.copy(id = "invalid id"),
        )
        assertEquals(listOf(user), communityCandidates(directory, "me"))
    }

    @Test
    fun openRepliesRequireExplicitPositiveLimitAndCanAlwaysBeTurnedOff() {
        for (type in PlatformAccountType.entries) {
            val base = communityDefaults(type)
            val draft = CommunityReplyDraft(base).copy(automatic = true, whitelist = false)
            assertEquals("", draft.limit)
            for (value in listOf("", "-1", "0", "1.5", "2147483648")) {
                assertEquals(R.string.community_limit_required, draft.copy(limit = value).error)
            }
            val enabled = draft.copy(limit = "7").applyTo(base)
            assertEquals(7, enabled.communityReplyLimit)
            assertFalse(enabled.rules.whitelistEnabled)
            assertTrue(enabled.hosting.autoReplyEnabled)
            assertFalse(enabled.hosting.manualEnabled)
            assertEquals(PlatformHostingMode.ALWAYS, enabled.hosting.mode)
            val disabled = draft.copy(automatic = false).applyTo(base)
            assertFalse(disabled.hosting.autoReplyEnabled)
            assertNull(disabled.communityReplyLimit)
        }
    }

    @Test
    fun allowlistWindowSpansMidnightAndPreservesUnrelatedRules() {
        val base = communityDefaults(PlatformAccountType.BOT)
        val original = base.copy(hosting = base.hosting.copy(zone = ZoneOffset.UTC))
        val draft = CommunityReplyDraft(original).copy(
            automatic = true, timed = true, start = "23:30", end = "01:15",
            whitelist = true, users = setOf("peer"),
        )
        assertEquals(R.string.community_invalid_time, draft.copy(end = "25:00").error)
        val next = draft.applyTo(original)
        assertEquals(PlatformHostingMode.TIME_WINDOW, next.hosting.mode)
        assertEquals(original.rules.copy(whitelistEnabled = true, communityUsers = setOf("peer")), next.rules)
        assertNull(next.communityReplyLimit)
        fun active(time: String) = communityAutomaticEnabled(next, Instant.parse("2027-01-01T${time}:00Z").toEpochMilli())
        assertTrue(active("23:30"))
        assertTrue(active("00:30"))
        assertFalse(active("01:15"))
        assertFalse(active("15:00"))
    }
}

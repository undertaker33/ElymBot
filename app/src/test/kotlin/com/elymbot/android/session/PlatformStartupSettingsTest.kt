package com.elymbot.android.session

import com.elymbot.core.contract.PlatformAccountType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformStartupSettingsTest {
    @Test
    fun communityPrefersSharedAndHonorsSingleSupportedType() {
        assertEquals(PlatformAccountType.SHARED, initialCommunityPlatformAccountType(PlatformAccountType.entries.toSet()))
        assertEquals(PlatformAccountType.SHARED, initialCommunityPlatformAccountType(setOf(PlatformAccountType.SHARED)))
        assertEquals(PlatformAccountType.BOT, initialCommunityPlatformAccountType(setOf(PlatformAccountType.BOT)))
        assertNull(initialCommunityPlatformAccountType(emptySet()))
    }

    @Test
    fun communityDefaultsLeaveRepliesAndPublicContextOff() {
        for (type in PlatformAccountType.entries) {
            val settings = communityPlatformAccountDefaults(type)
            assertEquals(type, settings.type)
            assertEquals(PlatformHostingMode.ALWAYS, settings.hosting.mode)
            assertFalse(settings.hosting.autoReplyEnabled)
            assertTrue(settings.rules.administrators.isEmpty())
            assertTrue(settings.rules.whitelistEnabled)
            assertEquals(PlatformPublicContext.Restricted, settings.publicContext)
        }
    }

    @Test
    fun savedSettingsAndRulesTakePrecedenceWithoutEvaluatingDefaults() {
        val saved = communityPlatformAccountDefaults(PlatformAccountType.BOT).let {
            it.copy(rules = it.rules.copy(users = setOf("selected-user")),
                hosting = it.hosting.copy(autoReplyEnabled = true))
        }
        val selected = selectPlatformStartupSettings(PlatformAccountType.entries.toSet(), saved) {
            error("Defaults must not replace a saved choice")
        }
        assertSame(saved, selected)
        assertNull(selectPlatformStartupSettings(setOf(PlatformAccountType.SHARED), saved) {
            error("An unsupported saved choice must not be overwritten")
        })
    }

    @Test
    fun noDefaultOrUnsupportedDefaultDoesNotSelectAnOrdinaryPlatform() {
        assertNull(selectPlatformStartupSettings(PlatformAccountType.entries.toSet(), null) { null })
        assertNull(selectPlatformStartupSettings(setOf(PlatformAccountType.BOT), null) {
            communityPlatformAccountDefaults(PlatformAccountType.SHARED)
        })
        val settings = selectPlatformStartupSettings(PlatformAccountType.entries.toSet(), null) {
            communityPlatformAccountDefaults(PlatformAccountType.SHARED)
        }
        assertEquals(PlatformAccountType.SHARED, settings?.type)
    }

    @Test
    fun laterAccountDefaultsKeepCommunityRestrictedAndOtherPlatformsUnchanged() {
        for (type in PlatformAccountType.entries) {
            assertEquals(communityPlatformAccountDefaults(type), platformAccountDefaultsForRuntime("community-test", type, true))
            assertEquals(platformAccountDefaultsForPlugin("qq", type), platformAccountDefaultsForRuntime("qq", type, false))
        }
    }
}

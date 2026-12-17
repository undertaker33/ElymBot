package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformCommandAllowlistTarget
import com.elymbot.core.contract.PlatformCommandParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqPlatformCommandParserTest {
    @Test
    fun parsesManagementTargetsAndAliasesWithoutChangingSettings() {
        val parser = QqPlatformCommandParser
        val aliases = mapOf("restart" to "reset", "op" to "help", "allow" to "wl")
        assertEquals(PlatformCommandParseResult.Session("/reset now"), parser.parseCommand("/restart now", aliases))
        assertEquals(PlatformCommandParseResult.Administrator("2000", true), parser.parseCommand("/op 2000", aliases))
        assertEquals(
            PlatformCommandParseResult.Allowlist(PlatformCommandAllowlistTarget.UserAndGroup("2000", "group:2000"), true),
            parser.parseCommand("/allow 2000", aliases),
        )
        assertEquals(
            PlatformCommandParseResult.Allowlist(PlatformCommandAllowlistTarget.GroupMember("group:3000", "2000"), false),
            parser.parseCommand("/dwl 2000_3000", aliases),
        )
        assertEquals(PlatformCommandParseResult.Invalid("op"), parser.parseCommand("/op 2000 extra", aliases))
        assertNull(parser.parseCommand("ordinary /op 2000", aliases))
    }
}

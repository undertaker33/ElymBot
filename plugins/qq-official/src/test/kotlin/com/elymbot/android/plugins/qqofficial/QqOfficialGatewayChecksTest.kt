package com.elymbot.android.plugins.qqofficial

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class QqOfficialGatewayChecksTest {
    @Test
    fun readyIdentityRequiresSameBotUserAndProofForAppScope() {
        val explicitApiBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", true)
        val missingApiBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", null)
        val explicitNonBot = QqOfficialBotIdentity("app!unit", "bot-user!unit", "Unit Bot", false)

        assertTrue(check(explicitApiBot, """{"id":"bot-user!unit"}"""))
        assertTrue(check(missingApiBot, """{"id":"bot-user!unit","bot":true}"""))
        assertFalse(check(missingApiBot, """{"id":"bot-user!unit"}"""))
        assertFalse(check(explicitApiBot, """{"id":"bot-user!unit","bot":false}"""))
        assertFalse(check(explicitApiBot, """{"id":"another-user","bot":true}"""))
        assertFalse(check(explicitApiBot, """{"id":"app!unit","bot":true}"""))
        assertFalse(check(explicitApiBot, """{"id":123,"bot":true}"""))
        assertFalse(check(explicitApiBot, """{"id":"bot-user!unit","bot":"true"}"""))
        assertFalse(check(explicitNonBot, """{"id":"bot-user!unit","bot":true}"""))
        assertTrue(QqOfficialGatewayChecks.sameVerifiedBotUser("bot-user!unit", explicitApiBot))
        assertFalse(QqOfficialGatewayChecks.sameVerifiedBotUser("old-bot-user!unit", explicitApiBot))
    }

    private fun check(identity: QqOfficialBotIdentity, readyUser: String): Boolean =
        QqOfficialGatewayChecks.readyIdentityMatches(
            appId = "app!unit",
            verifiedBot = identity,
            user = Json.parseToJsonElement(readyUser).jsonObject,
        )
}

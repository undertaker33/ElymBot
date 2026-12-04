package com.elymbot.android.plugins.qq

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqOneBotLoginIdentityTest {
    @Test
    fun resolvesLoggedInAccountFromAuthenticatedOneBotWhenWebUiHasNoUin() {
        val login = QqNapCatLoginStatus(isLoggedIn = true, qrContent = null, accountId = null, coreReady = true)

        assertEquals(
            "12345678901234567890",
            login.resolveAccountId(
                response("""{"status":"ok","retcode":0,"data":{"user_id":12345678901234567890}}"""),
            ),
        )
        assertEquals(
            "12345678901234567890",
            login.resolveAccountId(
                response("""{"status":"ok","retcode":0,"data":{"user_id":"12345678901234567890"}}"""),
            ),
        )
    }

    @Test
    fun rejectsUnreadyMismatchedAndMalformedOneBotIdentityResponses() {
        val expectedAccount = QqNapCatLoginStatus(isLoggedIn = true, qrContent = null, accountId = "1000", coreReady = true)
        val payload = response("""{"status":"ok","retcode":0,"data":{"user_id":1000}}""")
        assertEquals("1000", expectedAccount.resolveAccountId(payload))
        assertNull(expectedAccount.copy(accountId = "1001").resolveAccountId(payload))
        assertNull(expectedAccount.copy(accountId = "not-an-id").resolveAccountId(payload))
        assertNull(expectedAccount.copy(isLoggedIn = false).resolveAccountId(payload))
        assertNull(expectedAccount.copy(coreReady = false).resolveAccountId(payload))
        assertNull(expectedAccount.resolveAccountId(QqOneBotActionResult.Unknown))
        assertNull(expectedAccount.resolveAccountId(response("""{"status":"ok","retcode":"0","data":{"user_id":1000}}""")))
        assertNull(expectedAccount.resolveAccountId(response("""{"status":"ok","retcode":0,"data":{"user_id":1e3}}""")))
        assertNull(expectedAccount.resolveAccountId(response("""{"status":"ok","retcode":0,"data":{"user_id":-1}}""")))
        assertNull(
            expectedAccount.resolveAccountId(
                response("""{"status":"ok","retcode":0,"data":{"user_id":123456789012345678901}}"""),
            ),
        )
    }

    private fun response(payload: String): QqOneBotActionResult.Response =
        QqOneBotActionResult.Response(Json.parseToJsonElement(payload).jsonObject)
}

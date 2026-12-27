package com.elymbot.android.plugins.qqofficial

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOfficialApiClientTest {
    @Test
    fun currentBotKeepsAppIdSeparateFromBotUserIdAndAllowsPendingBotProof() = runBlocking {
        withServer(
            tokenResponse(),
            """{"id":"bot-user!unit","username":"Unit Bot"}""",
        ) { server ->
            val identity = api(server).currentBot()
            assertEquals("app!unit", identity.appId)
            assertEquals("bot-user!unit", identity.userId)
            assertEquals("Unit Bot", identity.displayName)
            assertNull(identity.botFlag)
            assertEquals("/app/getAppAccessToken", server.takeRequest().url.encodedPath)
            assertEquals("/users/@me", server.takeRequest().url.encodedPath)
        }
    }

    @Test
    fun currentBotRejectsFalseAndMalformedBotFlagButAcceptsTrueForSeparateUserId() = runBlocking {
        withServer(tokenResponse(), """{"id":"bot-user!unit","bot":false}""") { server ->
            val failure = runCatching { api(server).currentBot() }.exceptionOrNull()
            assertTrue(failure is QqOfficialApiFailure)
            assertEquals(QqOfficialApiFailureKind.AUTHENTICATION, (failure as QqOfficialApiFailure).kind)
        }
        withServer(tokenResponse(), """{"id":"bot-user!unit","bot":"false"}""") { server ->
            val failure = runCatching { api(server).currentBot() }.exceptionOrNull()
            assertTrue(failure is QqOfficialApiFailure)
            assertEquals(QqOfficialApiFailureKind.INVALID_RESPONSE, (failure as QqOfficialApiFailure).kind)
        }
        withServer(tokenResponse(), """{"id":"bot-user!unit","bot":"true"}""") { server ->
            val failure = runCatching { api(server).currentBot() }.exceptionOrNull()
            assertTrue(failure is QqOfficialApiFailure)
            assertEquals(QqOfficialApiFailureKind.INVALID_RESPONSE, (failure as QqOfficialApiFailure).kind)
        }
        withServer(tokenResponse(), """{"id":123,"bot":true}""") { server ->
            val failure = runCatching { api(server).currentBot() }.exceptionOrNull()
            assertTrue(failure is QqOfficialApiFailure)
            assertEquals(QqOfficialApiFailureKind.INVALID_RESPONSE, (failure as QqOfficialApiFailure).kind)
        }
        withServer(tokenResponse(), """{"id":"bot-user!unit","bot":true}""") { server ->
            val identity = api(server).currentBot()
            assertEquals("app!unit", identity.appId)
            assertEquals("bot-user!unit", identity.userId)
            assertEquals(true, identity.botFlag)
        }
    }

    @Test
    fun gatewayAcceptsOnlyDocumentedHttpsWebsocketAddresses() = runBlocking {
        withServer(
            tokenResponse(),
            """{"url":"wss://api.bot.qq.com/websocket","shards":1,"session_start_limit":{"remaining":2}}""",
        ) { server ->
            val gateway = api(server).gateway()
            assertEquals("https", gateway.url.scheme)
            assertEquals("api.bot.qq.com", gateway.url.host)
            assertEquals("/websocket", gateway.url.encodedPath)
        }
        withServer(
            tokenResponse(),
            """{"url":"wss://api.sgroup.qq.com/websocket/","shards":1,"session_start_limit":{"remaining":1}}""",
        ) { server ->
            val gateway = api(server).gateway()
            assertEquals("api.sgroup.qq.com", gateway.url.host)
            assertEquals("/websocket/", gateway.url.encodedPath)
        }
    }

    @Test
    fun gatewayRejectsUnexpectedHostQueryAndUnavailableSessionQuota() = runBlocking {
        for (body in listOf(
            """{"url":"wss://example.invalid/websocket","shards":1,"session_start_limit":{"remaining":1}}""",
            """{"url":"wss://api.bot.qq.com/websocket?token=x","shards":1,"session_start_limit":{"remaining":1}}""",
            """{"url":"wss://api.bot.qq.com/websocket","shards":1,"session_start_limit":{"remaining":0}}""",
        )) {
            withServer(tokenResponse(), body) { server ->
                val failure = runCatching { api(server).gateway() }.exceptionOrNull()
                assertTrue(failure is QqOfficialApiFailure)
            }
        }
    }

    @Test
    fun tokenLifetimeAcceptsBoundedNumericStringAndRejectsBoolean() = runBlocking {
        withServer("""{"access_token":"synthetic-token","expires_in":"7200"}""") { server ->
            assertTrue(api(server).accessToken().expiresAtNanos > System.nanoTime())
        }
        withServer("""{"access_token":"synthetic-token","expires_in":true}""") { server ->
            val failure = runCatching { api(server).accessToken() }.exceptionOrNull()
            assertTrue(failure is QqOfficialApiFailure)
            assertEquals(QqOfficialApiFailureKind.INVALID_RESPONSE, (failure as QqOfficialApiFailure).kind)
        }
    }

    @Test
    fun chunkedUploadCompletionUsesOfficialFilesEndpoint() = runBlocking {
        withServer(
            tokenResponse(),
            """{"file_uuid":"synthetic-file","file_info":"synthetic-info","ttl":60}""",
        ) { server ->
            val response = api(server).uploadCompleteC2C(
                "user!unit",
                buildJsonObject { put("upload_id", "upload!unit") },
            )
            assertEquals("synthetic-info", response["file_info"]?.toString()?.trim('"'))
            assertEquals("/app/getAppAccessToken", server.takeRequest().url.encodedPath)
            assertEquals("/v2/users/user!unit/files", server.takeRequest().url.encodedPath)
        }
        withServer(
            tokenResponse(),
            """{"file_uuid":"synthetic-file","file_info":"synthetic-info","ttl":60}""",
        ) { server ->
            api(server).uploadCompleteGroup(
                "group!unit",
                buildJsonObject { put("upload_id", "upload!unit") },
            )
            assertEquals("/app/getAppAccessToken", server.takeRequest().url.encodedPath)
            assertEquals("/v2/groups/group!unit/files", server.takeRequest().url.encodedPath)
        }
    }

    @Test
    fun userInfoAndInternalGroupBotStateUseDocumentedPaths() = runBlocking {
        withServer(
            tokenResponse(),
            """{"username":"Synthetic User","avatar":"https://example.invalid/avatar","allow_proactive_msg":true}""",
        ) { server ->
            api(server).userInfo("user!unit")
            assertEquals("/app/getAppAccessToken", server.takeRequest().url.encodedPath)
            assertEquals("/v2/users/user!unit/info", server.takeRequest().url.encodedPath)
        }
        withServer(
            tokenResponse(),
            """{"member_openid":"bot!unit","joined_at":"2026-12-27T00:00:00Z","allow_proactive_msg":false,"recv_msg_setting":"only_mention","member_role":"member"}""",
        ) { server ->
            api(server).groupBotState("group!unit")
            assertEquals("/app/getAppAccessToken", server.takeRequest().url.encodedPath)
            assertEquals("/v2/groups/group!unit/bot_state", server.takeRequest().url.encodedPath)
        }
    }

    private fun api(server: MockWebServer): QqOfficialApiClient = QqOfficialApiClient(
        appId = "app!unit",
        clientSecret = "synthetic-client-secret",
        http = QqOfficialHttp(OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()),
        apiOrigin = server.url("/"),
    )

    private fun withServer(vararg bodies: String, block: suspend (MockWebServer) -> Unit) = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            bodies.forEach { server.enqueue(MockResponse.Builder().code(200).body(it).build()) }
            block(server)
        } finally {
            server.close()
        }
    }

    private fun tokenResponse() = """{"access_token":"synthetic-token","expires_in":7200}"""
}

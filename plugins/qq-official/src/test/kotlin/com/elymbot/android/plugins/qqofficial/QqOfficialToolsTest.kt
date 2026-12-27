package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOfficialToolsTest {
    private val installation = ToolInstallationIdentity("qq-official", "synthetic-runtime")
    private val stableInstallation = ToolInstallationIdentity("qq-official", "host-stable-installation")
    private val account = QqOfficialAccount("app!unit", "synthetic-secret", "Unit Bot")

    @Test
    fun exposesOnlyPrivateUserInfoAsScopedReadOnlyTool() {
        val tools = createTools()
        assertEquals(setOf("qq_official_user_info"), tools.declarations.map { it.toolId }.toSet())
        assertEquals(setOf("qq_official_user_info"), tools.sources.map { it.definition.name }.toSet())
        assertTrue(tools.declarations.all { it.access.name == "ACCOUNT_READ" && it.requiresAccount && it.requiresTarget })
        assertTrue(tools.sources.all { it is com.elymbot.core.contract.ReadOnlyToolSource })
    }

    @Test
    fun userInfoResponseKeepsOnlyDocumentedNonPrivateFields() {
        val user = QqOfficialToolResponses.userInfo(
            Json.parseToJsonElement(
                """{"username":"Synthetic User","avatar":"https://example.invalid/avatar","union_openid":"union!unit","allow_proactive_msg":true}""",
            ).jsonObject,
        )
        assertEquals(setOf("username", "allow_proactive_msg"), user.keys)
        assertEquals("\"Synthetic User\"", user["username"].toString())
        assertEquals("true", user["allow_proactive_msg"].toString())
    }

    @Test
    fun errorOnlyAndMalformedUserInfoResponsesHaveNoEffectiveToolData() {
        val error = Json.parseToJsonElement("""{"code":40184001,"message":"friend relationship required"}""").jsonObject
        assertTrue(QqOfficialToolResponses.userInfo(error).isEmpty())
        assertTrue(QqOfficialToolResponses.effective(QqOfficialToolResponses.userInfo(error)) == null)

        val wrongTypes = Json.parseToJsonElement(
            """{"username":7,"allow_proactive_msg":"true","avatar":"private"}""",
        ).jsonObject
        assertTrue(QqOfficialToolResponses.userInfo(wrongTypes).isEmpty())
        assertTrue(QqOfficialToolResponses.effective(QqOfficialToolResponses.userInfo(wrongTypes)) == null)
    }

    @Test
    fun arbitraryArgumentsAndUnattestedTurnAreRejectedBeforeApiCall() = runBlocking {
        val tools = createTools()
        val source = tools.sources.single()
        val privateRoute = route(PlatformMessageScene.PRIVATE, "user!one")
        val privateContext = context(privateRoute, "message!private", attest = false)

        val forged = source.execute(
            ModelToolCall("forged", "qq_official_user_info", """{"userOpenId":"other-user"}"""),
            privateContext,
        ) {}
        assertEquals(ToolResultStatus.FAILED, forged.status)
        assertEquals("invalid_arguments", errorStatus(forged.content))
        assertTrue(!forged.content.contains("other-user"))

        val unattested = source.execute(
            ModelToolCall("read", "qq_official_user_info", "{}"),
            privateContext,
        ) {}
        assertEquals(ToolResultStatus.FAILED, unattested.status)
        assertEquals("not_authorized", errorStatus(unattested.content))
    }

    @Test
    fun userInfoRejectsGroupTargetBeforeApiClientAccess() = runBlocking {
        val tools = createTools(apiSupplier = { error("No API client may be requested for a group source") })
        val source = tools.sources.single()
        val groupRoute = route(PlatformMessageScene.GROUP, "member!one", conversationId = "group!one")
        val result = source.execute(
            ModelToolCall("group-read", "qq_official_user_info", "{}"),
            context(groupRoute, "message!group"),
        ) {}

        assertEquals(ToolResultStatus.FAILED, result.status)
        assertEquals("invalid_target", errorStatus(result.content))
    }

    @Test
    fun privateUserInfoAcceptsStableHostRouteWithSeparateRuntimeInstallation() = runBlocking {
        val server = MockWebServer()
        server.start()
        val http = QqOfficialHttp(OkHttpClient())
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"access_token":"synthetic-token","expires_in":7200}""").build())
            server.enqueue(MockResponse.Builder().code(200).body("""{"username":"Synthetic User","allow_proactive_msg":false}""").build())
            val client = QqOfficialApiClient(
                appId = account.appId,
                clientSecret = account.clientSecret,
                http = http,
                apiOrigin = server.url("/"),
            )
            val tools = createTools(apiSupplier = { client })
            val source = tools.sources.single()
            val privateRoute = route(PlatformMessageScene.PRIVATE, "user!one")
            val result = source.execute(
                ModelToolCall("read", "qq_official_user_info", "{}"),
                context(privateRoute, "message!private"),
            ) {}

            assertEquals(ToolResultStatus.SUCCESS, result.status)
            assertEquals("/app/getAppAccessToken", server.takeRequest().url.encodedPath)
            assertEquals("/v2/users/user!one/info", server.takeRequest().url.encodedPath)
        } finally {
            http.close()
            server.close()
        }
    }

    @Test
    fun userInfoRejectsWrongStableIdentityAccountTargetAndInitiatorBeforeApi() = runBlocking {
        var apiRequests = 0
        val tools = createTools(apiSupplier = {
            apiRequests++
            error("Rejected route must not request API client")
        })
        val source = tools.sources.single()
        val good = route(PlatformMessageScene.PRIVATE, "user!one")
        val cases = listOf(
            context(good.copy(installationIdentity = stableInstallation.copy(pluginId = "other")), "message!one") to "not_authorized",
            context(good.copy(installationIdentity = null), "message!one") to "not_authorized",
            context(good.copy(accountId = "app!other"), "message!one") to "not_authorized",
            context(good.copy(channelId = "other-platform"), "message!one") to "not_authorized",
            context(good.copy(conversationId = "user!unobserved"), "message!one") to "invalid_target",
            context(good, "message!one", initiator = good.copy(actorId = "user!other")) to "not_authorized",
            context(good, "message!one", attestedMessageId = "message!other") to "not_authorized",
            context(good, "", attestedMessageId = "") to "not_authorized",
            context(good, "message!one", runtimeIdentity = installation.copy(instanceId = "other")) to "account_changed",
        )

        for ((item, expected) in cases) {
            val result = source.execute(ModelToolCall("read", "qq_official_user_info", "{}"), item) {}
            assertEquals(ToolResultStatus.FAILED, result.status)
            assertEquals(expected, errorStatus(result.content))
        }
        assertEquals(0, apiRequests)
    }

    private fun createTools(
        apiSupplier: () -> QqOfficialApiClient = { error("Must not call API without an attested private turn") },
        runtimeIdentity: ToolInstallationIdentity = installation,
    ): QqOfficialTools {
        val directory = QqOfficialDirectory().apply {
            activate(account.appId, account.botName)
            observeGroup("group!one")
            observeGroupMember("group!one", "member!one", "Member")
            observePrivateUser("user!one", "User")
        }
        return QqOfficialTools(runtimeIdentity, directory, { account }, apiSupplier, { true })
    }

    private fun route(
        scene: PlatformMessageScene,
        actorId: String,
        conversationId: String = actorId,
    ) = MessageRoute(
        channelId = "qq-official",
        conversationId = conversationId,
        accountId = account.appId,
        actorId = actorId,
        installationIdentity = stableInstallation,
        scene = scene,
    )

    private fun context(
        route: MessageRoute,
        messageId: String,
        attest: Boolean = true,
        initiator: MessageRoute = route,
        attestedMessageId: String = messageId,
        runtimeIdentity: ToolInstallationIdentity = installation,
    ): ToolExecutionContext {
        val raw = ToolExecutionContext(
            sessionId = "synthetic-session",
            turnSequence = 1,
            attemptId = "synthetic-attempt",
            historyUpperBoundExclusive = 1,
            scope = ToolScope.MAIN_SESSION,
            inputMessage = AgentMessage(
                messageId = messageId,
                origin = route,
                target = route,
                segments = listOf(AgentMessageSegment.Text("synthetic")),
            ),
            installationIdentity = runtimeIdentity,
        )
        if (!attest) return raw
        val stamp = ToolExecutionContext::class.java.declaredMethods.single {
            it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
        }
        return stamp.invoke(raw, AgentTurnInitiator(initiator, attestedMessageId), false) as ToolExecutionContext
    }

    private fun errorStatus(content: String): String =
        Json.parseToJsonElement(content).jsonObject["status"]?.toString()?.trim('"').orEmpty()
}

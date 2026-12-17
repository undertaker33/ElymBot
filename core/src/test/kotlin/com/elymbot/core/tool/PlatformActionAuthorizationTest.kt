package com.elymbot.core.tool

import com.elymbot.core.contract.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformActionAuthorizationTest {
    private val installation = ToolInstallationIdentity("fixture", "install")
    private val arguments = """{"target":{"channelId":"fixture","accountId":"account","conversationId":"chat","scene":"PRIVATE","actorId":"owner"},"text":"hello"}"""

    @Test
    fun actionParserRejectsAdditionalTargetsAndMissingIdentityFields() {
        assertEquals("hello", PlatformActionArguments.parse(arguments, installation)?.text)
        assertNull(PlatformActionArguments.parse(arguments.replace("\"text\":", "\"other\":\"x\",\"text\":"), installation))
        assertNull(PlatformActionArguments.parse(arguments.replace("\"accountId\":\"account\",", ""), installation))
        assertNull(PlatformActionArguments.parse(arguments.replace("PRIVATE", "UNSPECIFIED"), installation))
    }

    @Test
    fun registryPassesOnlyTheApprovedCurrentActionToThePlugin() = runTest {
        val expected = requireNotNull(PlatformActionArguments.parse(arguments, installation))
        var executions = 0
        val source = object : ToolSource {
            override val definition = ToolDefinition("fixture.send", "Send", "Send text",
                """{"type":"object","properties":{"target":{"type":"object","properties":{"channelId":{"type":"string"},"accountId":{"type":"string"},"conversationId":{"type":"string"},"scene":{"type":"string"},"actorId":{"type":"string"}},"required":["channelId","accountId","conversationId","scene"]},"text":{"type":"string"}},"required":["target","text"]}""",
                setOf(ToolScope.MAIN_SESSION))
            override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit): ToolExecutionResult {
                assertEquals(expected, context.authorizedPlatformAction)
                executions++
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "sent")
            }
        }
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) = true
            override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext): ToolAccessDecision {
                if (!context.isToolInvocation) return ToolAccessDecision.Allowed
                return if (context.platformAction == expected) ToolAccessDecision.PlatformActionAllowed(expected)
                else ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
            }
        }
        val registry = ToolRegistry(emptyList(), registrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(installation))), accessPolicy = policy)
        val context = ToolExecutionContext("main", 1, "attempt", 1, ToolScope.MAIN_SESSION, "execution")
        val query = registry.executeObserved(ModelToolCall("query", "ToolQuery", "{}"), context, emptySet(), {}, {})
        val accepted = registry.executeObserved(ModelToolCall("send", "Send", arguments), context, query.queryReceipts, {}, {})
        assertEquals(ToolResultStatus.SUCCESS, accepted.materialization.modelResult.status)
        val rejected = registry.executeObserved(ModelToolCall("changed", "Send", arguments.replace("hello", "changed")), context, query.queryReceipts, {}, {})
        assertEquals(ToolResultStatus.REJECTED, rejected.materialization.modelResult.status)
        assertEquals(1, executions)
        assertTrue(expected.target.installationIdentity == installation)
    }
}

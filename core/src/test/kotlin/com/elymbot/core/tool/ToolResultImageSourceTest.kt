package com.elymbot.core.tool

import com.elymbot.core.contract.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultImageSourceTest {
    private val identity = ToolInstallationIdentity("reader", "installation-1")
    private val context = ToolExecutionContext("session", 4, "attempt", 4, ToolScope.MAIN_SESSION, "execution")
    private val call = ModelToolCall("read-1", "ReadPost", """{"post":"selected"}""")

    private class Source : ToolResultImageSource {
        override val definition = ToolDefinition(
            "test.read", "ReadPost", "Read an authorized post",
            """{"type":"object","properties":{"post":{"type":"string"}},"required":["post"],"additionalProperties":false}""",
            setOf(ToolScope.MAIN_SESSION),
        )
        var readOnly = true
        var reads = 0
        var onRead: () -> Unit = {}
        override fun isReadOnly(call: ModelToolCall) = readOnly
        override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit) =
            ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "post text")
        override suspend fun readToolImages(call: ModelToolCall, context: ToolExecutionContext): List<ModelContentPart.Image> {
            reads++
            onRead()
            return listOf(ModelContentPart.Image(byteArrayOf(1, 2), "image/png"))
        }
    }

    @Test
    fun onlySuccessfulQueriedCallsCanReadAndAuthorityIsRechecked() = runTest {
        val source = Source()
        var active = true
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                active && owner == ToolRegistrationOwner.Plugin(identity) && context.installationIdentity == identity
            override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                if (canAdvertise(definition, owner, context)) ToolAccessDecision.Allowed
                else ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_REPLACED)
        }
        val registry = ToolRegistry(emptyList(), registrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))), accessPolicy = policy)
        val unqueried = registry.executeObserved(call, context, emptySet(), {}, {})
        assertNull(unqueried.imageReceipt)
        val query = registry.executeObserved(ModelToolCall("query", "ToolQuery", """{"toolName":"ReadPost"}"""), context, emptySet(), {}, {})
        val executed = registry.executeObserved(call, context, query.queryReceipts, {}, {})
        assertNotNull(executed.imageReceipt)
        val receipt = requireNotNull(executed.imageReceipt)
        assertEquals(identity, receipt.context.installationIdentity)
        assertEquals(1, registry.readToolImages(receipt, query.queryReceipts).size)
        assertTrue(registry.readToolImages(receipt, emptySet()).isEmpty())
        active = false
        assertTrue(registry.readToolImages(receipt, query.queryReceipts).isEmpty())
        assertEquals(1, source.reads)
        active = true
        source.onRead = { active = false }
        assertTrue(registry.readToolImages(receipt, query.queryReceipts).isEmpty())
        active = true
        source.onRead = { error("image unavailable") }
        assertTrue(registry.readToolImages(receipt, query.queryReceipts).isEmpty())
        source.onRead = { throw CancellationException("cancelled") }
        try {
            registry.readToolImages(receipt, query.queryReceipts)
            throw AssertionError("Cancellation must propagate")
        } catch (_: CancellationException) {
            // Cancellation is not converted into a missing image.
        }
        source.readOnly = false
        assertTrue(registry.readToolImages(receipt, query.queryReceipts).isEmpty())
        assertNull(registry.executeObserved(call, context, query.queryReceipts, {}, {}).imageReceipt)
    }

    @Test
    fun receiptCannotBeUsedByAnotherInstallationOrSource() = runTest {
        val source = Source()
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) = true
            override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) = ToolAccessDecision.Allowed
        }
        fun registry(implementation: Source, installation: ToolInstallationIdentity) = ToolRegistry(
            emptyList(), registrations = listOf(ToolRegistration(implementation, ToolRegistrationOwner.Plugin(installation))), accessPolicy = policy,
        )
        val original = registry(source, identity)
        val query = original.executeObserved(ModelToolCall("query", "ToolQuery", """{"toolName":"ReadPost"}"""), context, emptySet(), {}, {})
        val receipt = requireNotNull(original.executeObserved(call, context, query.queryReceipts, {}, {}).imageReceipt)
        assertTrue(registry(Source(), identity).readToolImages(receipt, query.queryReceipts).isEmpty())
        assertTrue(registry(source, ToolInstallationIdentity("reader", "installation-2")).readToolImages(receipt, query.queryReceipts).isEmpty())
        assertTrue(original.readToolImages(receipt.copy(context = context.copy(attemptId = "other", installationIdentity = identity)), query.queryReceipts).isEmpty())
    }

    @Test
    fun liveBindingRejectsChangedMissingOrReauthorizedAccountWithTheSameInstallation() = runTest {
        val source = Source()
        var account: String? = "first"
        var authorityRevision = 0L
        val policy = object : ToolAccessPolicy, ToolImageAccessPolicy {
            override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) = true
            override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                ToolAccessDecision.Allowed

            override fun currentToolImageBinding(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner.Plugin,
                context: ToolAccessContext,
            ): ToolImageAccessBinding? = account?.let { ToolImageAccessBinding.Account(it, authorityRevision) }
        }
        val registry = ToolRegistry(emptyList(),
            registrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))), accessPolicy = policy)
        val query = registry.executeObserved(ModelToolCall("query", "ToolQuery", """{"toolName":"ReadPost"}"""), context, emptySet(), {}, {})
        val original = registry.executeObserved(call, context, query.queryReceipts, {}, {})
        val receipt = requireNotNull(original.imageReceipt)
        assertEquals(1, registry.readToolImages(receipt, query.queryReceipts).size)

        account = "second"
        assertTrue(registry.authorizeToolImage(receipt))
        assertTrue(!registry.hasCurrentToolImageAccess(receipt, query.queryReceipts))
        assertTrue(registry.readToolImages(receipt, query.queryReceipts).isEmpty())

        account = null
        val executed = registry.executeObserved(call, context, query.queryReceipts, {}, {})
        assertNull(executed.imageReceipt)
        assertEquals("post text", executed.materialization.modelResult.content)
        assertEquals(1, source.reads)

        account = "first"
        authorityRevision++
        assertTrue(registry.authorizeToolImage(receipt))
        assertTrue(!registry.hasCurrentToolImageAccess(receipt, query.queryReceipts))
        assertTrue(registry.readToolImages(receipt, query.queryReceipts).isEmpty())
        assertEquals("post text", original.materialization.modelResult.content)
        assertEquals(1, source.reads)

        val fresh = registry.executeObserved(call.copy(callId = "read-2"), context, query.queryReceipts, {}, {})
        val freshReceipt = requireNotNull(fresh.imageReceipt)
        assertEquals(1, registry.readToolImages(freshReceipt, query.queryReceipts).size)
    }
}

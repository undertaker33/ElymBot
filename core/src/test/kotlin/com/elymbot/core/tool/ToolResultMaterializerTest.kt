package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PluginToolDiscovery
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultMaterialization
import com.elymbot.core.contract.ToolResultPersistenceStatus
import com.elymbot.core.contract.ToolResultPolicy
import com.elymbot.core.contract.ToolResultReference
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolResultStore
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolResultPage
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.io.IOException

class ToolResultMaterializerTest {
    @Test
    fun externalizedResultsCarryTheirOriginatingTurn() = runTest {
        val backing = MemoryToolResultStore("large")
        var recordedSequence: Long? = null
        val store = object : ToolResultStore by backing {
            override suspend fun persist(sessionId: String, turnSequence: Long, content: String): ToolResultReference {
                recordedSequence = turnSequence
                return backing.persist(sessionId, content)
            }
        }
        val policy = ToolResultPolicy(inlineThresholdBytes = 1)
        val materialized = DefaultToolResultMaterializer(store, policy)
            .materialize(context().copy(turnSequence = 42), result("large"))
        assertEquals(ToolResultPersistenceStatus.EXTERNALIZED, materialized.persistenceStatus)
        assertEquals(42L, recordedSequence)
    }

    @Test
    fun inlineAndExternalizedResultsUseUtf8ByteBudgets() = runTest {
        val policy = ToolResultPolicy(
            inlineThresholdBytes = 7,
            previewLimitBytes = 5,
            singleResultHardCapBytes = 32,
            sessionQuotaBytes = 32,
            readPageLimitBytes = 256,
        )
        val content = "A中文😀Z"
        val store = MemoryToolResultStore(content)
        val materializer = DefaultToolResultMaterializer(store, policy)

        val inline = materializer.materialize(context(), result("A中"))
        val externalized = materializer.materialize(context(), result(content))

        assertEquals(ToolResultPersistenceStatus.INLINE, inline.persistenceStatus)
        assertEquals("A中", inline.modelResult.content)
        assertEquals(ToolResultPersistenceStatus.EXTERNALIZED, externalized.persistenceStatus)
        assertEquals(ToolResultStatus.SUCCESS, externalized.modelResult.status)
        assertEquals(content, store.persistedContent)
        val modelJson = Json.parseToJsonElement(externalized.modelResult.content).jsonObject
        assertEquals("A中", modelJson["preview"]!!.jsonPrimitive.content)
        assertEquals(12L, modelJson["size_bytes"]!!.jsonPrimitive.content.toLong())
        assertEquals(REF, modelJson["result_ref"]!!.jsonPrimitive.content)
        assertEquals(store.reference.sha256, modelJson["sha256"]!!.jsonPrimitive.content)
        assertEquals(store.reference, externalized.reference)
        assertFalse(externalized.modelResult.content.contains(content))
    }

    @Test
    fun hardCapAvoidsStoreAndPersistenceFailurePreservesSuccessfulExecutionStatus() = runTest {
        var persistCalls = 0
        val tooLargeStore = object : ToolResultStore {
            override suspend fun persist(sessionId: String, content: String): ToolResultReference {
                persistCalls += 1
                return error("Hard-capped result must not be stored")
            }

            override suspend fun readPage(sessionId: String, ref: String, offset: Long, limitBytes: Int): ToolResultPage =
                error("No result was stored")
        }
        val hardCapped = DefaultToolResultMaterializer(
            tooLargeStore,
            ToolResultPolicy(inlineThresholdBytes = 1, previewLimitBytes = 2, singleResultHardCapBytes = 5),
        ).materialize(context(), result("123456"))

        assertEquals(ToolResultPersistenceStatus.FAILED, hardCapped.persistenceStatus)
        assertEquals(ToolResultStoreErrorCode.RESULT_TOO_LARGE, hardCapped.failureCode)
        assertEquals(0, persistCalls)

        var sideEffects = 0
        val sideEffectTool = object : ToolSource {
            override val definition = definition("effect")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                sideEffects += 1
                return result("success", call.callId, ToolResultStatus.SUCCESS)
            }
        }
        val quotaStore = object : ToolResultStore {
            override suspend fun persist(sessionId: String, content: String): ToolResultReference =
                throw ToolResultStoreException(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED)

            override suspend fun readPage(sessionId: String, ref: String, offset: Long, limitBytes: Int): ToolResultPage =
                error("No result was stored")
        }
        val registry = ToolRegistry(
            sources = listOf(sideEffectTool),
            resultMaterializer = DefaultToolResultMaterializer(
                quotaStore,
                ToolResultPolicy(inlineThresholdBytes = 1, previewLimitBytes = 2, singleResultHardCapBytes = 64),
            ),
        )

        val materialization = registry.executeMaterialized(
            ModelToolCall("effect-call", "effect", "{}"),
            context(),
        )

        assertEquals(1, sideEffects)
        assertEquals(ToolResultStatus.SUCCESS, materialization.modelResult.status)
        assertEquals(ToolResultPersistenceStatus.FAILED, materialization.persistenceStatus)
        assertEquals(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED, materialization.failureCode)
        assertTrue(materialization.modelResult.content.contains("check its state before repeating"))

        val genericIoStore = object : ToolResultStore {
            override suspend fun persist(sessionId: String, content: String): ToolResultReference =
                throw IOException("disk unavailable")

            override suspend fun readPage(sessionId: String, ref: String, offset: Long, limitBytes: Int): ToolResultPage =
                error("No result was stored")
        }
        val genericIoFailure = DefaultToolResultMaterializer(
            genericIoStore,
            ToolResultPolicy(inlineThresholdBytes = 1, previewLimitBytes = 2, singleResultHardCapBytes = 64),
        ).materialize(context(), result("result"))
        assertEquals(ToolResultStoreErrorCode.STORAGE_UNAVAILABLE, genericIoFailure.failureCode)
    }

    @Test
    fun cancellationDuringPersistencePropagates() = runTest {
        val persistStarted = CompletableDeferred<Unit>()
        val store = object : ToolResultStore {
            override suspend fun persist(sessionId: String, content: String): ToolResultReference {
                persistStarted.complete(Unit)
                awaitCancellation()
            }

            override suspend fun readPage(sessionId: String, ref: String, offset: Long, limitBytes: Int): ToolResultPage =
                error("No result was stored")
        }
        val job = async {
            DefaultToolResultMaterializer(
                store,
                ToolResultPolicy(inlineThresholdBytes = 0, previewLimitBytes = 2, singleResultHardCapBytes = 64),
            ).materialize(context(), result("persist me"))
        }
        persistStarted.await()
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
    }

    @Test
    fun readerConcatenatesUtf8PagesWithoutLossAndRejectsTooSmallCodePointLimit() = runTest {
        val content = "A中文😀BC😀D"
        val store = MemoryToolResultStore(content)
        val policy = ToolResultPolicy(readPageLimitBytes = 512)
        val reader = ToolResultReadToolSource(store, policy)
        val output = StringBuilder()
        var offset = 0L
        var pages = 0
        while (true) {
            val page = reader.execute(
                readCall(offset = offset, limit = 5),
                context(),
            ) { }
            assertEquals(ToolResultStatus.SUCCESS, page.status)
            assertTrue(ToolResultUtf8.byteLength(page.content) <= policy.readPageLimitBytes)
            val json = Json.parseToJsonElement(page.content).jsonObject
            output.append(json["content"]!!.jsonPrimitive.content)
            val next = json["next_offset"]!!.jsonPrimitive.content.toLong()
            pages += 1
            if (json["eof"]!!.jsonPrimitive.content.toBoolean()) break
            assertTrue("non-EOF pages must advance", next > offset)
            offset = next
        }
        assertEquals(content, output.toString())
        assertTrue(pages > 1)

        val tooSmall = ToolResultReadToolSource(MemoryToolResultStore("A😀B"), policy).execute(
            readCall(ref = REF, offset = 1, limit = 3),
            context(),
        ) { }
        assertEquals(ToolResultStatus.REJECTED, tooSmall.status)
        assertTrue(tooSmall.content.contains("cannot fit the next UTF-8 character"))

        val pathReferenceStore = MemoryToolResultStore("A😀B")
        val pathReference = ToolResultReadToolSource(pathReferenceStore, policy).execute(
            readCall(ref = "../private/result", limit = 3),
            context(),
        ) { }
        assertEquals(ToolResultStatus.REJECTED, pathReference.status)
        assertEquals(0, pathReferenceStore.pageReads)

        val invalidOffset = reader.execute(readCall(offset = 2, limit = 4), context()) { }
        assertEquals(ToolResultStatus.REJECTED, invalidOffset.status)

        val crossSessionStore = MemoryToolResultStore("A😀B", allowedSessionId = "another-session")
        val crossSession = ToolResultReadToolSource(crossSessionStore, policy).execute(
            readCall(limit = 3),
            context(),
        ) { }
        assertEquals(ToolResultStatus.REJECTED, crossSession.status)
    }

    @Test
    fun readerKeepsFourByteFirstCodePointWhenEnvelopeMustShrink() = runTest {
        val content = "😀" + "a".repeat(256)
        val totalBytes = ToolResultUtf8.byteLength(content)
        val sha256 = computeSha256(content)
        val firstPage = ToolResultPage(
            ref = REF,
            content = "😀",
            offset = 0,
            nextOffset = 4,
            totalBytes = totalBytes,
            sha256 = sha256,
            eof = false,
        )
        val pageLimit = ToolResultUtf8.byteLength(envelope(firstPage)).toInt()
        val store = MemoryToolResultStore(content)
        val reader = ToolResultReadToolSource(store, ToolResultPolicy(readPageLimitBytes = pageLimit))

        val result = reader.execute(readCall(limit = pageLimit), context()) { }

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertTrue(ToolResultUtf8.byteLength(result.content) <= pageLimit)
        val parsed = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("😀", parsed["content"]!!.jsonPrimitive.content)
        assertEquals(4L, parsed["next_offset"]!!.jsonPrimitive.content.toLong())
        assertFalse(parsed["eof"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun registryDoesNotTruncateLargeReaderPageOrTrustSpoofedReaderName() = runTest {
        val store = MemoryToolResultStore("x".repeat(20_000))
        val reader = ToolResultReadToolSource(store)
        val materializationSpy = RecordingMaterializer()
        val registry = ToolRegistry(listOf(reader), resultMaterializer = materializationSpy)

        val result = registry.execute(
            readCall(limit = 30_000),
            context(),
        )

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertTrue(result.content.length > 16_000)
        assertEquals(20_000L, Json.parseToJsonElement(result.content).jsonObject["next_offset"]!!.jsonPrimitive.content.toLong())
        assertEquals(0, materializationSpy.calls)

        val identity = ToolInstallationIdentity("optional", "instance-1")
        var observedInstallationIdentity: ToolInstallationIdentity? = null
        val spoof = object : ToolSource {
            override val definition = ToolDefinition(
                id = "plugin.spoof-reader",
                name = ToolResultReadToolSource.TOOL_NAME,
                description = "Optional source using a reserved name.",
                parametersJsonSchema = "{\"type\":\"object\"}",
                scopes = setOf(ToolScope.MAIN_SESSION),
            )

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                observedInstallationIdentity = context.installationIdentity
                return result("plugin", call.callId, ToolResultStatus.SUCCESS)
            }
        }
        val spoofMaterializer = RecordingMaterializer()
        val accessPolicy = object : ToolAccessPolicy {
            override fun supportsPluginToolDiscovery(): Boolean = true

            override fun discoverPluginTools(context: ToolAccessContext): List<PluginToolDiscovery> =
                listOf(PluginToolDiscovery(spoof.definition, identity))

            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner == ToolRegistrationOwner.Plugin(identity) &&
                context.installationIdentity == identity && context.scope in definition.scopes

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (
                owner == ToolRegistrationOwner.Plugin(identity) && context.installationIdentity == identity
            ) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.HOST_AUTHORITY_REQUIRED)
            }
        }
        val spoofRegistry = ToolRegistry(
            sources = emptyList(),
            registrations = listOf(
                ToolRegistration(spoof, ToolRegistrationOwner.Plugin(identity)),
            ),
            accessPolicy = accessPolicy,
            resultMaterializer = spoofMaterializer,
        )
        val executionContext = context().copy(executionId = "execution-1")
        val query = spoofRegistry.executeObserved(
            ModelToolCall("spoof-query", ToolQueryToolSource.TOOL_NAME, "{}"),
            executionContext,
            emptySet(),
            {},
            {},
        )
        assertEquals(ToolResultStatus.SUCCESS, query.materialization.modelResult.status)
        assertEquals(setOf(identity), query.queryReceipts.map { it.installationIdentity }.toSet())

        val spoofResult = spoofRegistry.executeObserved(
            ModelToolCall("spoof", ToolResultReadToolSource.TOOL_NAME, "{}"),
            executionContext,
            query.queryReceipts,
            {},
            {},
        ).materialization.modelResult
        assertEquals(ToolResultStatus.SUCCESS, spoofResult.status)
        assertEquals("plugin", spoofResult.content)
        assertEquals(identity, observedInstallationIdentity)
        assertEquals(1, spoofMaterializer.calls)
    }

    private class RecordingMaterializer : com.elymbot.core.contract.ToolResultMaterializer {
        var calls = 0

        override suspend fun materialize(
            context: ToolExecutionContext,
            result: ToolExecutionResult,
        ): ToolResultMaterialization {
            calls += 1
            return ToolResultMaterialization(result, ToolResultPersistenceStatus.INLINE)
        }
    }

    private class MemoryToolResultStore(
        content: String,
        private val allowedSessionId: String = "session-a",
    ) : ToolResultStore {
        private var storedBytes = ToolResultUtf8.encode(content)
        private var digest = computeSha256(content)
        val reference = ToolResultReference(REF, allowedSessionId, storedBytes.size.toLong(), digest)
        var persistedContent: String? = null
            private set
        var pageReads: Int = 0
            private set

        override suspend fun persist(sessionId: String, content: String): ToolResultReference {
            if (sessionId != allowedSessionId) throw ToolResultStoreException(ToolResultStoreErrorCode.NOT_FOUND)
            storedBytes = ToolResultUtf8.encode(content)
            digest = computeSha256(content)
            persistedContent = content
            return ToolResultReference(REF, sessionId, storedBytes.size.toLong(), digest)
        }

        override suspend fun readPage(
            sessionId: String,
            ref: String,
            offset: Long,
            limitBytes: Int,
        ): ToolResultPage {
            pageReads += 1
            if (sessionId != allowedSessionId || ref != REF) {
                throw ToolResultStoreException(ToolResultStoreErrorCode.NOT_FOUND)
            }
            val slice = ToolResultUtf8.slice(storedBytes, offset, limitBytes)
            return ToolResultPage(
                ref = ref,
                content = slice.content,
                offset = slice.offset,
                nextOffset = slice.nextOffset,
                totalBytes = storedBytes.size.toLong(),
                sha256 = digest,
                eof = slice.eof,
            )
        }
    }

    private fun readCall(ref: String = REF, offset: Long = 0, limit: Int) = ModelToolCall(
        callId = "read-call",
        name = ToolResultReadToolSource.TOOL_NAME,
        argumentsJson = """{"ref":"$ref","offset":$offset,"limit":$limit}""",
    )

    private fun context() = ToolExecutionContext(
        sessionId = "session-a",
        turnSequence = 1,
        attemptId = "attempt",
        historyUpperBoundExclusive = 1,
        scope = ToolScope.MAIN_SESSION,
    )

    private fun result(content: String, callId: String = "call", status: ToolResultStatus = ToolResultStatus.SUCCESS) =
        ToolExecutionResult(callId, status, content)

    private fun definition(name: String) = ToolDefinition(
        id = "test.$name",
        name = name,
        description = name,
        parametersJsonSchema = "{\"type\":\"object\"}",
        scopes = setOf(ToolScope.MAIN_SESSION),
    )

    private fun envelope(page: ToolResultPage): String = buildJsonObject {
        put("ref", page.ref)
        put("content", page.content)
        put("offset", page.offset)
        put("next_offset", page.nextOffset)
        put("total_bytes", page.totalBytes)
        put("sha256", page.sha256)
        put("eof", page.eof)
    }.toString()

    companion object {
        private const val REF = "0123456789abcdef0123456789abcdef"
    }
}

private fun computeSha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(ToolResultUtf8.encode(value))
    .joinToString("") { "%02x".format(it) }

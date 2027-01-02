package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.*
import com.elymbot.android.runtime.background.PlatformMessageNotificationEvent
import com.elymbot.android.runtime.background.PlatformNotificationEventOrigin
import com.elymbot.android.runtime.background.PlatformNotificationEventState
import com.elymbot.android.session.AppToolAccessPolicy
import com.elymbot.android.session.ElymBotSessionService
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.*
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Signed web-search plugin, production configuration and ToolQuery paths. No network calls are made. */
@RunWith(AndroidJUnit4::class)
class T04WebHostIntegrationTest {
    @Test
    fun configurationAndRevocationAreCheckedAcrossRealQueries() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("t04WebProbe") == "true")
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val artifacts = File(base.cacheDir, "t04-web-search-probe")
        val packageFile = File(artifacts, "web-search-probe.elymbot-plugin")
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(File(artifacts, "probe-publisher-public.der").readBytes()),
        )
        val expectation = PluginPackageExpectation("elymbot", "web-search", "0.3.0-t04.1", "elymbot-plugin-api-v2",
            setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"), publicKey)
        val root = File(base.cacheDir, "t04-web-search-test-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("$name-${root.name}", mode)
        }
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = PluginRuntimeManager(context)
        val aliases = mutableSetOf<String>()
        val fakeKey = "synthetic-${UUID.randomUUID()}"
        var service: ElymBotSessionService? = null
        try {
            manager.restore { null }
            val identity = manager.install(packageFile, expectation).installationIdentity
            fun rememberAlias(runtime: ToolInstallationIdentity) {
                val directory = requireNotNull(manager.activePluginDataDirectory(runtime))
                val hash = MessageDigest.getInstance("SHA-256").digest(directory.absolutePath.toByteArray(Charsets.UTF_8))
                aliases += "elymbot.web." + hash.joinToString("") { "%02x".format(it) }
            }
            rememberAlias(identity)
            val stable = ToolInstallationIdentity("web-search", requireNotNull(manager.activeInstallationId(identity)))
            val declarations = listOf("web_fetch", "web_search", "web_extract").associateWith {
                requireNotNull(manager.activeToolDeclaration(identity, it))
            }
            assertTrue(declarations.getValue("web_fetch").configurationKeys.isEmpty())
            assertEquals(setOf("tavily_key"), declarations.getValue("web_search").configurationKeys)
            assertEquals(setOf("tavily_key"), declarations.getValue("web_extract").configurationKeys)
            val repository = ElymBotDataRepository(context, database)
            database.personaDao().insert(PersonaEntity("t04-web", "Probe", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
            repository.initialize()
            database.modelConfigurationDao().upsertService(ModelServiceEntity(
                id = "probe", provider = "test", name = "Probe", baseUrl = "https://probe.invalid/v1",
                modelId = "test", catalogValue = "[]",
            ))
            database.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity("Text", "probe", "test"))
            val permissions = AppToolPermissionStore(context)
            val policy = AppToolAccessPolicy(manager, permissions,
                originVisible = { access, source -> requireNotNull(service).toolOriginVisible(access, source) },
                authorizeOrigin = { access, source -> requireNotNull(service).authorizeToolPermissionOrigin(access, source) },
                platformToolVisible = { access, declaration -> requireNotNull(service).platformToolVisible(access, declaration) },
                platformToolAccess = { access, declaration -> requireNotNull(service).platformToolAccess(access, declaration) },
            )
            val step = AtomicInteger()
            val notifications = Channel<PlatformMessageNotificationEvent>(Channel.UNLIMITED)
            val gateway = object : ModelGateway {
                override suspend fun listModels(serviceId: String) = listOf("test")
                override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
                    model = model, availability = CapabilityStatus.SUPPORTED, vision = CapabilityStatus.UNSUPPORTED,
                    structuredToolCalls = CapabilityStatus.SUPPORTED,
                )
                private fun call(id: String, name: String, args: String) =
                    ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall(id, name, args)))
                private fun status(request: ModelRequest, id: String, name: String): String {
                    val message = request.messages.last { it.role == ModelRole.TOOL && it.toolCallId == id }
                    val text = message.content.filterIsInstance<ModelContentPart.Text>().single().value
                    val tools = Json.parseToJsonElement(text).jsonObject.getValue("tools").jsonArray
                    return tools.map { it.jsonObject }.single { it.getValue("toolName").jsonPrimitive.content == name }
                        .getValue("status").jsonPrimitive.content
                }
                private fun result(request: ModelRequest, id: String) =
                    request.messages.last { it.role == ModelRole.TOOL && it.toolCallId == id }
                        .content.filterIsInstance<ModelContentPart.Text>().single().value
                override suspend fun complete(request: ModelRequest): ModelResponse {
                    check(request.messages.none { message -> message.content.filterIsInstance<ModelContentPart.Text>().any { fakeKey in it.value } })
                    return when (step.getAndIncrement()) {
                        0 -> {
                            assertTrue(request.tools.none { it.name == "web_search" || it.name == "web_extract" })
                            call("list", "ToolQuery", "{}")
                        }
                        1 -> {
                            assertEquals("available", status(request, "list", "web_fetch"))
                            assertEquals("precondition_missing", status(request, "list", "web_search"))
                            assertEquals("precondition_missing", status(request, "list", "web_extract"))
                            assertEquals(PlatformUiActionResult.Completed, requireNotNull(service).updatePluginConfiguration("main", stable, "tavily_key", fakeKey))
                            call("search-query", "ToolQuery", """{"toolName":"web_search"}""")
                        }
                        2 -> {
                            assertEquals("available", status(request, "search-query", "web_search"))
                            assertTrue(request.tools.any { it.name == "web_search" })
                            call("extract-query", "ToolQuery", """{"toolName":"web_extract"}""")
                        }
                        3 -> {
                            assertEquals("available", status(request, "extract-query", "web_extract"))
                            requireNotNull(service).setToolPermission(ToolPermissionKey("web_search", ToolPermissionSource.APP_MAIN), ToolPermissionLevel.DENY)
                            // This argument is rejected by the plugin before any network request if the host gate fails.
                            call("revoked", "web_search", """{"query":"https://example.invalid/"}""")
                        }
                        4 -> {
                            assertTrue(result(request, "revoked").contains("not authorized"))
                            requireNotNull(service).setToolPermission(ToolPermissionKey("web_search", ToolPermissionSource.APP_MAIN), ToolPermissionLevel.ALLOW)
                            requireNotNull(service).setToolPermission(ToolPermissionKey("web_extract", ToolPermissionSource.APP_MAIN), ToolPermissionLevel.DENY)
                            call("revoked-extract", "web_extract", """{"url":"http://127.0.0.1/"}""")
                        }
                        5 -> {
                            assertTrue(result(request, "revoked-extract").contains("not authorized"))
                            requireNotNull(service).setToolPermission(ToolPermissionKey("web_extract", ToolPermissionSource.APP_MAIN), ToolPermissionLevel.ALLOW)
                            call("search-again", "ToolQuery", """{"toolName":"web_search"}""")
                        }
                        6 -> {
                            assertEquals("available", status(request, "search-again", "web_search"))
                            assertEquals(PlatformUiActionResult.Completed, requireNotNull(service).updatePluginConfiguration("main", stable, "tavily_key", ""))
                            call("cleared-search", "web_search", """{"query":"https://example.invalid/"}""")
                        }
                        7 -> {
                            assertTrue(result(request, "cleared-search").contains("precondition"))
                            // Loopback is rejected before DNS or HTTP if authorization regresses.
                            call("cleared-extract", "web_extract", """{"url":"http://127.0.0.1/"}""")
                        }
                        8 -> {
                            assertTrue(result(request, "cleared-extract").contains("precondition"))
                            call("after-clear", "ToolQuery", "{}")
                        }
                        9 -> {
                            assertEquals("available", status(request, "after-clear", "web_fetch"))
                            assertEquals("precondition_missing", status(request, "after-clear", "web_search"))
                            assertEquals("precondition_missing", status(request, "after-clear", "web_extract"))
                            call("reply", "reply", """{"messages":[{"text":"Probe complete"}]}""")
                        }
                        10 -> ModelResponse("", ModelFinishReason.STOP)
                        else -> error("Unexpected model request")
                    }
                }
            }
            val host = ElymBotSessionService(context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository), modelGateway = gateway,
                agentRuntime = ReActAgentRuntime(gateway, ContextCompiler(repository.historyStore, repository.historyStore, gateway),
                    repository.historyStore, maxModelCalls = 16),
                commandParser = DefaultSlashCommandParser(), scope = scope, pluginRuntimeManager = manager,
                toolPermissionStore = permissions, toolAccessPolicy = policy, toolRegistrations = manager::activeRegistrations,
                notificationEventSink = { notifications.trySend(it) })
            service = host
            val sequence = requireNotNull(database.conversationDao().get("main")).nextTurnSequence
            host.send("main", "Run the local permission probe", null)
            val turn = withTimeout(30_000) {
                database.turnDao().observeForSession("main").first { turns -> turns.any { it.sequence == sequence && it.status != "RUNNING" } }
                    .first { it.sequence == sequence }
            }
            assertEquals("Probe stopped at model step ${step.get()}, failure category ${turn.failureKind}", "COMPLETED", turn.status)
            assertEquals("Probe model step count", 11, step.get())
            val notification = withTimeout(5_000) { notifications.receive() }
            assertEquals("main", notification.sessionId)
            assertEquals(PlatformNotificationEventOrigin.REPLY_DELIVERY, notification.origin)
            assertEquals(PlatformNotificationEventState.DELIVERED, notification.state)
            assertTrue(notification.eventId.isNotBlank())
            assertTrue(notification.content?.body == "Probe complete")
            assertFalse(notification.content?.body?.contains(fakeKey) == true)
            assertEquals(PlatformUiActionResult.Completed, host.updatePluginConfiguration("main", stable, "tavily_key", fakeKey))
            manager.disable("web-search")
            assertFalse(manager.isToolConfigured(identity, "web_search"))
            assertNull(manager.withActivePluginHandle("web-search", identity, PluginConfigurationHandle::class.java) { true })
            val enabled = manager.enable("web-search", expectation).installationIdentity
            assertNotEquals(identity, enabled)
            assertTrue(manager.isToolConfigured(enabled, "web_search"))
            assertFalse(manager.isToolConfigured(identity, "web_search"))
            manager.uninstall("web-search", deleteData = true)
            val reinstalled = manager.install(packageFile, expectation).installationIdentity
            rememberAlias(reinstalled)
            assertFalse(manager.isToolConfigured(reinstalled, "web_search"))
            assertFalse(manager.isToolConfigured(enabled, "web_search"))
            assertNull(manager.withActivePluginHandle("web-search", enabled, PluginConfigurationHandle::class.java) { true })
            assertTrue(manager.isToolConfigured(reinstalled, "web_fetch"))
            assertTrue(host.updatePluginConfiguration("main", stable, "tavily_key", fakeKey) is PlatformUiActionResult.Rejected)
            val extra = withTimeoutOrNull(1_000) { notifications.receive() }
            assertTrue("Unexpected additional notification", extra == null)
        } finally {
            runCatching { manager.uninstall("web-search", deleteData = true) }
            service?.let { runCatching { it.stop("main") } }
            scope.cancel()
            database.close()
            runCatching {
                val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                aliases.forEach { store.deleteEntry(it) }
            }
            base.deleteSharedPreferences("elymbot_tool_permissions-${root.name}")
            base.deleteSharedPreferences("elymbot_time_awareness_preferences-${root.name}")
            root.deleteRecursively()
        }
    }
}

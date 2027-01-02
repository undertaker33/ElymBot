package com.elymbot.android.session

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.TimeAwarenessPreferences
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelToolCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ToolPermissionHostIntegrationTest {
    @Test
    fun runningAppTurnsRecheckRestrictionsAndKeepPersonaIndependent() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val root = File(base.cacheDir, "tool-permissions-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("$name-${root.name}", mode)
        }
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: ElymBotSessionService? = null
        try {
            val store = AppToolPermissionStore(context)
            val time = TimeAwarenessPreferences(context)
            time.setEnabled(true)
            val manager = PluginRuntimeManager(context)
            val history = JsonlSessionHistoryStore(File(root, "history"))
            val repository = ElymBotDataRepository(context, database, historyStore = history)
            database.personaDao().insert(PersonaEntity(
                id = "permission-persona", name = "Permission test", description = "", tagsValue = "",
                prompt = "", favorite = false, coverPath = null, atlasTile = 0,
                coverX = 0.5f, coverY = 0.5f, avatarX = 0.5f, avatarY = 0.5f, sortOrder = 0,
            ))
            repository.initialize()
            database.modelConfigurationDao().upsertService(ModelServiceEntity(
                id = "permission-model", provider = "test", name = "Permission test",
                baseUrl = "https://permission.invalid/v1", modelId = "test", catalogValue = "[]",
            ))
            database.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity("Text", "permission-model", "test"))
            val step = AtomicInteger()
            val gateway = object : ModelGateway {
                override suspend fun listModels(serviceId: String): List<String> = listOf("test")
                override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
                    model = model, availability = CapabilityStatus.SUPPORTED,
                    vision = CapabilityStatus.UNSUPPORTED, structuredToolCalls = CapabilityStatus.SUPPORTED,
                )

                override suspend fun complete(request: ModelRequest): ModelResponse {
                    val index = step.getAndIncrement()
                    val result = request.messages.lastOrNull { it.role == ModelRole.TOOL && it.toolCallId == "clock" }
                        ?.content?.filterIsInstance<ModelContentPart.Text>()?.singleOrNull()?.value.orEmpty()
                    return when (index) {
                        0 -> {
                            assertTrue(request.tools.any { it.name == "CurrentTime" })
                            store.set(ToolPermissionKey("elymbot.current-time", ToolPermissionSource.APP_MAIN), ToolPermissionLevel.DENY)
                            call("clock", "CurrentTime", "{}")
                        }
                        1 -> {
                            assertTrue(result.contains("not authorized for this tool"))
                            assertTrue(request.tools.none { it.name == "CurrentTime" })
                            call("reply", "reply", """{"messages":[{"text":"Main finished"}]}""")
                        }
                        2 -> ModelResponse("", ModelFinishReason.STOP)
                        3 -> {
                            assertTrue(request.tools.any { it.name == "CurrentTime" })
                            call("clock", "CurrentTime", "{}")
                        }
                        4 -> {
                            assertTrue(result.contains("timeZoneId"))
                            call("reply", "reply", """{"messages":[{"text":"Persona finished"}]}""")
                        }
                        5 -> ModelResponse("", ModelFinishReason.STOP)
                        else -> error("Unexpected model request $index")
                    }
                }

                private fun call(id: String, name: String, args: String) = ModelResponse(
                    "", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall(id, name, args)),
                )
            }
            val runtime = ReActAgentRuntime(gateway, ContextCompiler(history, history, gateway), history)
            val policy = AppToolAccessPolicy(
                pluginRuntimeManager = manager, permissionStore = store,
                originVisible = { access, source -> requireNotNull(service).toolOriginVisible(access, source) },
                authorizeOrigin = { access, source -> requireNotNull(service).authorizeToolPermissionOrigin(access, source) },
                timeAwarenessEnabled = { time.enabled.value },
            )
            val host = ElymBotSessionService(
                context = context, repository = repository, connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = gateway, agentRuntime = runtime, commandParser = DefaultSlashCommandParser(), scope = scope,
                pluginRuntimeManager = manager, toolPermissionStore = store, toolAccessPolicy = policy,
                timeAwarenessPreferences = time,
            )
            service = host
            suspend fun sendAndAwait(sessionId: String) {
                val sequence = requireNotNull(database.conversationDao().get(sessionId)).nextTurnSequence
                host.send(sessionId, "Read the current time", null)
                val terminal = withTimeout(15_000) {
                    database.turnDao().observeForSession(sessionId).first { turns ->
                        turns.any { it.sequence == sequence && it.status != "RUNNING" }
                    }.first { it.sequence == sequence }
                }
                assertEquals("COMPLETED", terminal.status)
            }
            sendAndAwait("main")
            sendAndAwait(host.newSession("permission-persona"))
            assertEquals(6, step.get())
            assertEquals(ToolPermissionLevel.DENY, AppToolPermissionStore(context).effective(
                ToolPermissionKey("elymbot.current-time", ToolPermissionSource.APP_MAIN),
            ))
        } finally {
            service?.let { runCatching { it.stop("main") } }
            scope.cancel()
            database.close()
            base.deleteSharedPreferences("elymbot_tool_permissions-${root.name}")
            base.deleteSharedPreferences("elymbot_time_awareness_preferences-${root.name}")
            root.deleteRecursively()
        }
    }
}

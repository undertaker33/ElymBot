package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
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
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.tool.MaterialFileToolKind
import com.elymbot.core.tool.MaterialFileToolSource
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/** Production host assembly with only the model transport and the isolated SAF provider replaced. */
internal class MaterialSessionHarness(base: Context, calls: List<ModelToolCall> = emptyList()) {
    val documents = MaterialIntegrationDocuments(base)
    val context = documents.context
    val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
    val history = JsonlSessionHistoryStore(File(documents.root, "history"))
    val assets = PrivateAssetStore(context, documents.space.resolver, File(documents.root, "assets"), documents.space)
    val repository = ElymBotDataRepository(context, database, assets = assets, historyStore = history)
    val permissions = AppToolPermissionStore(context)
    val gateway = ScriptedMaterialGateway(calls)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var service: ElymBotSessionService
        private set

    suspend fun initialize() {
        database.personaDao().insert(PersonaEntity(PERSONA, "Material fixture", "", "", "", false, null,
            0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
        repository.initialize()
        database.modelConfigurationDao().upsertService(ModelServiceEntity(
            "fixture-model", "test", "Local fixture", "https://material.invalid/v1", "test", "[]",
        ))
        database.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity("Text", "fixture-model", "test"))

        val plugins = PluginRuntimeManager(context)
        val projection = MaterialDocumentProjection(context.cacheDir)
        val baseHistory = AppAuthorizedHistoryReader(history) { service.readAuthorizedHistoryImage(it) }
        val reader = AppHistoryMaterialReader(baseHistory, history, repository.materialArchive, database,
            { service.authorizeMaterialAccess(it, "core.history-read") }, projection)
        val compiler = ContextCompiler(reader, history, gateway)
        val runtime = ReActAgentRuntime(gateway, compiler, reader, continuationStore = repository.continuationStore)
        val files = AppMaterialFileAccess(documents.space.documents,
            { context, id -> service.materialPermission(context, id) },
            { context, action, content -> service.requestFileOperationConfirmation(context, action, content) }, projection)
        val registrations = MaterialFileToolKind.entries.map { ToolRegistration(MaterialFileToolSource(it, files)) }
        val policy = AppToolAccessPolicy(plugins, permissions,
            originVisible = { context, source -> service.toolOriginVisible(context, source) },
            authorizeOrigin = { context, source -> service.authorizeToolPermissionOrigin(context, source) })
        service = ElymBotSessionService(context = context, repository = repository, historyStore = history,
            connectionProvider = RoomModelServiceConnectionProvider(repository), modelGateway = gateway,
            agentRuntime = runtime, commandParser = DefaultSlashCommandParser(), scope = scope,
            pluginRuntimeManager = plugins, toolPermissionStore = permissions, toolAccessPolicy = policy,
            toolRegistrations = { registrations }, contextCompiler = compiler)
        repository.materialArchive.start(scope)
    }

    suspend fun selectTree() {
        check(service.setMediaSpace(documents.tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
    }

    suspend fun startTurn(sessionId: String = "main") {
        service.send(sessionId, "Use the supplied fixture operations.", null)
    }

    suspend fun awaitTurn(sessionId: String = "main"): String = withTimeout(30_000) {
        database.turnDao().observeForSession(sessionId).first { turns -> turns.any { it.status != "RUNNING" } }
            .last { it.status != "RUNNING" }.status
    }

    suspend fun close() {
        if (::service.isInitialized) {
            val ids = listOf("main") + database.conversationDao().getAllDedicated().map { it.id }
            ids.forEach { runCatching { service.stop(it) } }
        }
        scope.coroutineContext[Job]?.cancelAndJoin()
        database.close()
        documents.close()
    }

    companion object { const val PERSONA = "material-fixture-persona" }
}

internal class ScriptedMaterialGateway(calls: List<ModelToolCall>) : ModelGateway {
    @Volatile private var calls = calls
    private val step = AtomicInteger()
    @Volatile var results: Map<String, String> = emptyMap()
        private set
    @Volatile var advertised: Set<String> = emptySet()
        private set

    fun prepare(next: List<ModelToolCall>) {
        check(step.get() == 0 || step.get() == 3)
        calls = next
        results = emptyMap()
        advertised = emptySet()
        step.set(0)
    }

    override suspend fun listModels(serviceId: String): List<String> = listOf("test")
    override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
        model, CapabilityStatus.SUPPORTED, CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED,
    )
    override suspend fun complete(request: ModelRequest): ModelResponse = when (step.getAndIncrement()) {
        0 -> {
            advertised = request.tools.mapTo(mutableSetOf()) { it.name }
            ModelResponse("", ModelFinishReason.TOOL_CALLS, calls)
        }
        1 -> {
            results = request.messages.filter { it.role == ModelRole.TOOL }.associate { message ->
                requireNotNull(message.toolCallId) to message.content.filterIsInstance<ModelContentPart.Text>().single().value
            }
            ModelResponse("", ModelFinishReason.TOOL_CALLS,
                listOf(ModelToolCall("reply", "reply", """{"messages":[{"text":"Fixture complete"}]}""")))
        }
        2 -> ModelResponse("", ModelFinishReason.STOP)
        else -> error("Unexpected model request")
    }
}

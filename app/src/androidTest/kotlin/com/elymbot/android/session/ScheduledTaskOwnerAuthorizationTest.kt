package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.android.data.PlatformTurnRouteEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScheduledTaskOwnerAuthorizationTest {
    @Test
    fun runningOriginalOwnerPrivateRouteIsRecheckedAgainstLiveBindingAndSettings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val root = File(context.cacheDir, "task-owner-test-${UUID.randomUUID()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val identity = ToolInstallationIdentity("qq", "owner-installation")
        val settings = QqPlatformSettings(allowedPrivateUserIds = setOf("owner"))
        val handle = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(settings)
        val access = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle)
        val gateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String): List<String> = emptyList()
            override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("Unexpected model call")
            override suspend fun complete(request: ModelRequest): ModelResponse = error("Unexpected model call")
        }
        try {
            database.personaDao().insert(PersonaEntity("persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
            val repository = ElymBotDataRepository(context, database, historyStore = JsonlSessionHistoryStore(root))
            repository.initialize()
            val main = requireNotNull(database.conversationDao().getMain()).id
            database.turnDao().insert(TurnEntity(main, 1, "execution", "attempt", "RUNNING", 0, null,
                "persona", "Persona", "", null, null, null, null, null, false))
            val routes = database.platformRouteDao()
            val owner = PlatformOwnerBindingEntity("qq", identity.instanceId, "qq", "bot-account", "private:owner", "owner",
                updatedAtEpochMillis = 1)
            val inbound = PlatformInboundInboxEntity(
                id = "inbound", pluginId = "qq", installationInstanceId = identity.instanceId,
                channelId = "qq", accountId = "bot-account", conversationId = "private:owner", actorId = "owner",
                messageId = "message", sessionId = main, processing = "TRIGGER_AGENT", historyVisibility = "PRIVATE",
                policyRevision = 1, status = "RUNNING", text = "request", targetChannelId = "qq",
                targetConversationId = "private:owner", targetAccountId = "bot-account", targetActorId = "owner",
                referenceMessageId = null, turnSequence = 1, receivedAtEpochMillis = Long.MAX_VALUE, updatedAtEpochMillis = 1,
            )
            routes.upsertOwnerBinding(owner)
            routes.insertInbound(inbound)
            routes.insertTurnRoute(PlatformTurnRouteEntity(main, 1, "qq", identity.instanceId, "qq", "bot-account",
                "private:owner", "owner", "qq", "private:owner", "bot-account", "owner", null))
            // This fixture exercises the resolver against a running turn without starting recovery.
            scope.cancel()
            val service = ElymBotSessionService(context, repository, RoomModelServiceConnectionProvider(repository), gateway,
                AgentRuntime { error("Unexpected agent execution") }, DefaultSlashCommandParser(), scope = scope,
                platformInboundRuntimeAccess = access)
            val route = MessageRoute("qq", "private:owner", "bot-account", "owner")
            assertEquals(route, service.authorizedScheduledTaskQqRoute(main, 1))
            assertNull(service.authorizedScheduledTaskQqRoute("other", 1))
            val replyContext = ReplySubmissionContext(main, "execution", "attempt", 1, 0, 0, "reply")
            val snapshot = AppReplyTargetSnapshotProvider(database, platformAccess = access).snapshot(replyContext)
            assertEquals(route, snapshot.targets.single().route)
            val unavailableAccess = object : PlatformInboundRuntimeAccess {
                override fun isActive(identity: ToolInstallationIdentity) = true
                override suspend fun <Result> withActivePlatformHandle(
                    identity: ToolInstallationIdentity,
                    action: suspend (PlatformPluginHandle) -> Result,
                ): Result? = null
            }
            val denied = runCatching {
                AppReplyTargetSnapshotProvider(database, PluginRuntimeManager(context), unavailableAccess).snapshot(replyContext)
            }.exceptionOrNull()
            assertTrue(denied is ReplyTargetAuthorizationException)
            routes.upsertOwnerBinding(owner.copy(ownerBound = false))
            assertNull(service.authorizedScheduledTaskQqRoute(main, 1))
            routes.upsertOwnerBinding(owner.copy(accountId = "other"))
            assertNull(service.authorizedScheduledTaskQqRoute(main, 1))
            routes.upsertOwnerBinding(owner.copy(installationInstanceId = "replaced"))
            assertNull(service.authorizedScheduledTaskQqRoute(main, 1))
            routes.upsertOwnerBinding(owner)
            handle.updateSettings(1, QqPlatformSettings())
            assertNull(service.authorizedScheduledTaskQqRoute(main, 1))
        } finally {
            scope.cancel()
            scope.coroutineContext[Job]?.join()
            database.close()
            root.deleteRecursively()
        }
    }
}

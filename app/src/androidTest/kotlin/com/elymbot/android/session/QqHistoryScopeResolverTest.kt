package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.android.data.ReplyDeliveryEntity
import com.elymbot.android.data.ReplySubmissionEntity
import com.elymbot.android.data.RetiredReplyReceiptEntity
import com.elymbot.android.data.TurnEntity
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqHistoryScopeResolverTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val identity = ToolInstallationIdentity(PLUGIN_ID, INSTALLATION_ID)

    @Test
    fun snapshotUsesOnlyLiveAuthorizedRoutesAndConfirmedReplyBoundaries() = runBlocking {
        val database = newDatabase()
        try {
            seedDatabase(database)
            seedBindings(database)
            seedReplyBoundaries(database)

            var installationActive = true
            val runtimeState = MutableStateFlow(
                PlatformRuntimeState(phase = PlatformRuntimePhase.CONNECTED, accountId = ACCOUNT_ID),
            )
            val settingsState = MutableStateFlow(
                QqPlatformSettingsSnapshot(
                    revision = 4,
                    settings = QqPlatformSettings(
                        whitelistEnabled = true,
                        allowedPrivateUserIds = setOf("100", "200", "206"),
                        publicGroupHistoryGroupIds = setOf("300"),
                    ),
                ),
            )
            val resolver = resolver(database, runtimeState, settingsState) { installationActive }

            val snapshot = resolver.historyScopeSnapshot()
            assertEquals(ACCOUNT_ID, snapshot.verifiedAccountId)
            assertEquals(3, snapshot.scopes.size)
            assertEquals(
                setOf("private:100", "private:200", "group:300"),
                snapshot.scopes.map { it.route.conversationId }.toSet(),
            )
            assertEquals(1, snapshot.scopes.count { it.route.conversationId == "private:100" })

            val ownerScope = snapshot.scopes.single { it.route.conversationId == "private:100" }
            assertEquals("100", ownerScope.privatePeerId)
            assertEquals("private-100-latest", ownerScope.lastOwnReplyMessageId)
            assertEquals(null, ownerScope.lastOwnReplyMessageSequence)

            val retiredPrivateScope = snapshot.scopes.single { it.route.conversationId == "private:200" }
            assertEquals("private-200-retired", retiredPrivateScope.lastOwnReplyMessageId)

            val groupScope = snapshot.scopes.single { it.route.conversationId == "group:300" }
            assertEquals(null, groupScope.route.actorId)
            assertEquals("group-300-later-send-actor-401", groupScope.lastOwnReplyMessageId)

            assertTrue(
                resolver.verifyBackfillScope(
                    origin = MessageRoute("qq", "private:200", ACCOUNT_ID, "200"),
                    historyVisibility = PlatformHistoryVisibility.PRIVATE,
                    policyRevision = snapshot.policyRevision,
                ),
            )
            assertFalse(
                resolver.verifyBackfillScope(
                    origin = MessageRoute("qq", "private:200", ACCOUNT_ID, "201"),
                    historyVisibility = PlatformHistoryVisibility.PRIVATE,
                    policyRevision = snapshot.policyRevision,
                ),
            )
            assertTrue(
                resolver.verifyBackfillScope(
                    origin = MessageRoute("qq", "group:300", ACCOUNT_ID, "400"),
                    historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
                    policyRevision = snapshot.policyRevision,
                ),
            )

            settingsState.value = settingsState.value.copy(
                revision = 5,
                settings = settingsState.value.settings.copy(allowedPrivateUserIds = setOf("100", "206")),
            )
            val updatedSnapshot = resolver.historyScopeSnapshot()
            assertNotEquals(snapshot.policyRevision, updatedSnapshot.policyRevision)
            assertFalse(
                resolver.verifyBackfillScope(
                    origin = MessageRoute("qq", "private:200", ACCOUNT_ID, "200"),
                    historyVisibility = PlatformHistoryVisibility.PRIVATE,
                    policyRevision = snapshot.policyRevision,
                ),
            )
            assertFalse(updatedSnapshot.scopes.any { it.route.conversationId == "private:200" })

            database.platformRouteDao().markOwnerUnbound(
                pluginId = PLUGIN_ID,
                installationInstanceId = INSTALLATION_ID,
                accountId = ACCOUNT_ID,
                autoGrantedPrivatePermission = true,
                now = 20L,
            )
            val staleOwnerSnapshot = resolver.historyScopeSnapshot()
            assertFalse(staleOwnerSnapshot.scopes.any { it.route.conversationId == "private:100" })

            runtimeState.value = runtimeState.value.copy(phase = PlatformRuntimePhase.CONNECTING)
            assertEquals("", resolver.historyScopeSnapshot().verifiedAccountId)
            runtimeState.value = runtimeState.value.copy(phase = PlatformRuntimePhase.CONNECTED)
            installationActive = false
            assertEquals("", resolver.historyScopeSnapshot().policyRevision)
        } finally {
            database.close()
        }
    }

    private fun resolver(
        database: ElymBotDatabase,
        runtimeState: MutableStateFlow<PlatformRuntimeState>,
        settingsState: MutableStateFlow<QqPlatformSettingsSnapshot>,
        isActive: () -> Boolean,
    ) = QqHistoryScopeResolver(
        identity = identity,
        database = database,
        isInstallationActive = { isActive() },
        runtimeState = runtimeState,
        settingsState = settingsState,
        inboundPolicyAllows = { conversationId, actorId, historyVisibility, settings ->
            when (historyVisibility) {
                PlatformHistoryVisibility.PRIVATE.name -> {
                    conversationId == "private:$actorId" &&
                        (!settings.whitelistEnabled || actorId in settings.allowedUserIds ||
                            actorId in settings.allowedPrivateUserIds ||
                            actorId in settings.adminUserIds && settings.adminPrivateBypassWhitelistEnabled)
                }
                PlatformHistoryVisibility.GROUP_PUBLIC.name ->
                    conversationId.removePrefix("group:") in settings.publicGroupHistoryGroupIds
                else -> false
            }
        },
    )

    private suspend fun seedDatabase(database: ElymBotDatabase) {
        database.personaDao().insert(
            PersonaEntity(
                id = PERSONA_ID,
                name = "History scope test persona",
                description = "",
                tagsValue = "",
                prompt = "",
                favorite = false,
                coverPath = null,
                atlasTile = 0,
                coverX = 0.5f,
                coverY = 0.5f,
                avatarX = 0.5f,
                avatarY = 0.5f,
                sortOrder = 0,
            ),
        )
        insertConversation(database, sessionId = "main", kind = "MAIN", mainKey = "main")
        listOf(
            SESSION_OWNER_DUPLICATE,
            SESSION_PRIVATE_ALLOWED,
            SESSION_PRIVATE_DISALLOWED,
            SESSION_GROUP_PUBLIC,
            SESSION_GROUP_PUBLIC_OTHER_SENDER,
            SESSION_GROUP_MEMBER,
            SESSION_GROUP_NOT_SELECTED,
            SESSION_GROUP_UNRELATED,
            SESSION_GROUP_OLD_INSTALLATION,
            SESSION_ACCOUNT_MISMATCH,
            SESSION_INSTANCE_MISMATCH,
            SESSION_PRIVATE_INVALID_ACTOR,
        ).forEach { sessionId -> insertConversation(database, sessionId) }
    }

    private suspend fun seedBindings(database: ElymBotDatabase) {
        val dao = database.platformRouteDao()
        dao.upsertOwnerBinding(
            PlatformOwnerBindingEntity(
                pluginId = PLUGIN_ID,
                installationInstanceId = INSTALLATION_ID,
                channelId = PLUGIN_ID,
                accountId = ACCOUNT_ID,
                conversationId = "private:100",
                actorId = "100",
                ownerBound = true,
                autoGrantedPrivatePermission = true,
                updatedAtEpochMillis = 10L,
            ),
        )
        listOf(
            binding(SESSION_OWNER_DUPLICATE, "private:100", "100", PRIVATE),
            binding(SESSION_PRIVATE_ALLOWED, "private:200", "200", PRIVATE),
            binding(SESSION_PRIVATE_DISALLOWED, "private:201", "201", PRIVATE),
            binding(SESSION_GROUP_PUBLIC, "group:300", "", GROUP_PUBLIC),
            binding(SESSION_GROUP_MEMBER, "group:301:member:401", "401", GROUP_MEMBER),
            binding(SESSION_GROUP_NOT_SELECTED, "group:302", "", GROUP_PUBLIC),
            binding(SESSION_ACCOUNT_MISMATCH, "private:202", "202", PRIVATE).copy(accountId = "999"),
            binding(SESSION_INSTANCE_MISMATCH, "private:203", "203", PRIVATE)
                .copy(installationInstanceId = "old-instance"),
            binding(SESSION_PRIVATE_INVALID_ACTOR, "private:205", "206", PRIVATE),
        ).forEach { dao.insertBinding(it) }
    }

    private suspend fun seedReplyBoundaries(database: ElymBotDatabase) {
        val ownerRoute = MessageRoute(PLUGIN_ID, "private:100", ACCOUNT_ID, "100")
        insertReply(database, SESSION_OWNER_DUPLICATE, 1, 1, ownerRoute, "private-100-old")
        insertReply(database, SESSION_OWNER_DUPLICATE, 2, 1, ownerRoute, "private-100-latest")
        insertReply(database, SESSION_OWNER_DUPLICATE, 3, 1, ownerRoute, null)
        insertReply(database, SESSION_OWNER_DUPLICATE, 4, 1, ownerRoute, "private-100-pending", status = "PENDING")
        insertReply(
            database,
            SESSION_OWNER_DUPLICATE,
            5,
            1,
            ownerRoute.copy(actorId = "999"),
            "private-100-unrelated-actor",
            deliveredAtEpochMillis = 500L,
        )

        insertReply(
            database,
            SESSION_GROUP_PUBLIC,
            7,
            1,
            MessageRoute(PLUGIN_ID, "group:300", ACCOUNT_ID, "400"),
            "group-300-earlier-send-actor-400",
            deliveredAtEpochMillis = 100L,
        )
        insertReply(
            database,
            SESSION_GROUP_PUBLIC_OTHER_SENDER,
            1,
            1,
            MessageRoute(PLUGIN_ID, "group:300", ACCOUNT_ID, "401"),
            "group-300-later-send-actor-401",
            deliveredAtEpochMillis = 200L,
        )
        insertReply(
            database,
            SESSION_GROUP_UNRELATED,
            1,
            1,
            MessageRoute(PLUGIN_ID, "group:301", ACCOUNT_ID, "402"),
            "group-301-unrelated",
            deliveredAtEpochMillis = 300L,
        )
        insertReply(
            database,
            SESSION_GROUP_OLD_INSTALLATION,
            1,
            1,
            MessageRoute(PLUGIN_ID, "group:300", ACCOUNT_ID, "403"),
            "group-300-old-installation",
            deliveredAtEpochMillis = 400L,
            installationInstanceId = "old-instance",
        )
        database.retiredReplyDao().insertReceipts(
            listOf(
                RetiredReplyReceiptEntity(
                    id = "retired-private-200",
                    sessionId = SESSION_PRIVATE_ALLOWED,
                    turnSequence = 99,
                    messageId = "retired-private-message",
                    targetKey = "reply-target-private-200",
                    channelId = PLUGIN_ID,
                    conversationId = "private:200",
                    accountId = ACCOUNT_ID,
                    actorId = "200",
                    pluginId = PLUGIN_ID,
                    installationInstanceId = INSTALLATION_ID,
                    status = "DELIVERED",
                    remoteMessageId = "private-200-retired",
                    retiredAtEpochMillis = 30L,
                ),
            ),
        )
    }

    private suspend fun insertReply(
        database: ElymBotDatabase,
        sessionId: String,
        turnSequence: Long,
        messageIndex: Int,
        route: MessageRoute,
        remoteMessageId: String?,
        status: String = "DELIVERED",
        deliveredAtEpochMillis: Long = turnSequence,
        installationInstanceId: String = INSTALLATION_ID,
    ) {
        val executionId = "execution-$sessionId-$turnSequence"
        val attemptId = "attempt-$sessionId-$turnSequence"
        val messageId = "message-$sessionId-$turnSequence-$messageIndex"
        val targetKey = "reply-target-${route.conversationId}"
        val conversation = database.conversationDao().get(sessionId) ?: error("Missing test conversation")
        database.turnDao().insert(
            TurnEntity(
                sessionId = sessionId,
                sequence = turnSequence,
                executionId = executionId,
                attemptId = attemptId,
                status = "COMPLETED",
                startedAt = turnSequence,
                finishedAt = turnSequence + 1,
                personaId = conversation.personaId,
                personaName = "History scope test persona",
                personaPrompt = "",
                primaryServiceId = null,
                primaryModelId = null,
                visionServiceId = null,
                visionModelId = null,
                failureKind = null,
                retryable = false,
            ),
        )
        database.messageDao().insert(
            MessageEntity(
                id = messageId,
                sessionId = sessionId,
                turnSequence = turnSequence,
                messageIndex = messageIndex,
                role = "ASSISTANT",
                text = "Confirmed test reply",
                category = "OUTBOX",
                status = null,
                author = null,
            ),
        )
        database.replySubmissionDao().insert(
            ReplySubmissionEntity(
                messageId = messageId,
                sessionId = sessionId,
                turnSequence = turnSequence,
                executionId = executionId,
                attemptId = attemptId,
                toolStepOrdinal = 0,
                toolCallOrdinal = 0,
                messageOrdinal = messageIndex,
                toolCallId = "",
                suggestedDelayMillis = 0,
                historyVisibilityTargetKey = targetKey,
                acceptedAtEpochMillis = turnSequence,
            ),
        )
        database.replyDeliveryDao().insert(
            ReplyDeliveryEntity(
                id = "delivery-$messageId",
                messageId = messageId,
                targetKey = targetKey,
                targetKind = "PLATFORM",
                channelId = route.channelId,
                conversationId = route.conversationId,
                accountId = route.accountId,
                actorId = route.actorId,
                pluginId = PLUGIN_ID,
                installationInstanceId = installationInstanceId,
                status = status,
                historyVisibilityGate = true,
                availableAtEpochMillis = turnSequence,
                remoteMessageId = remoteMessageId,
                failureCode = null,
                updatedAtEpochMillis = deliveredAtEpochMillis,
            ),
        )
    }

    private suspend fun insertConversation(
        database: ElymBotDatabase,
        sessionId: String,
        kind: String = "DEDICATED",
        mainKey: String? = null,
    ) {
        database.conversationDao().insert(
            ConversationEntity(
                id = sessionId,
                kind = kind,
                personaId = PERSONA_ID,
                title = null,
                mainKey = mainKey,
                currentCheckpointId = "checkpoint-$sessionId",
                nextTurnSequence = 1,
                unread = false,
                createdAt = 1,
                lastActivityAt = 1,
            ),
        )
    }

    private fun binding(
        sessionId: String,
        conversationId: String,
        actorId: String,
        historyVisibility: String,
    ) = PlatformConversationBindingEntity(
        pluginId = PLUGIN_ID,
        installationInstanceId = INSTALLATION_ID,
        channelId = PLUGIN_ID,
        accountId = ACCOUNT_ID,
        conversationId = conversationId,
        actorId = actorId,
        sessionId = sessionId,
        historyVisibility = historyVisibility,
        createdAtEpochMillis = 1,
        updatedAtEpochMillis = 1,
    )

    private fun newDatabase() = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    private companion object {
        const val PLUGIN_ID = "qq"
        const val INSTALLATION_ID = "qq-installation-current"
        const val ACCOUNT_ID = "123456"
        const val PERSONA_ID = "history-scope-test-persona"
        const val SESSION_OWNER_DUPLICATE = "session-owner-duplicate"
        const val SESSION_PRIVATE_ALLOWED = "session-private-allowed"
        const val SESSION_PRIVATE_DISALLOWED = "session-private-disallowed"
        const val SESSION_GROUP_PUBLIC = "session-group-public"
        const val SESSION_GROUP_PUBLIC_OTHER_SENDER = "session-group-public-other-sender"
        const val SESSION_GROUP_MEMBER = "session-group-member"
        const val SESSION_GROUP_NOT_SELECTED = "session-group-not-selected"
        const val SESSION_GROUP_UNRELATED = "session-group-unrelated"
        const val SESSION_GROUP_OLD_INSTALLATION = "session-group-old-installation"
        const val SESSION_ACCOUNT_MISMATCH = "session-account-mismatch"
        const val SESSION_INSTANCE_MISMATCH = "session-instance-mismatch"
        const val SESSION_PRIVATE_INVALID_ACTOR = "session-private-invalid-actor"
        const val PRIVATE = "PRIVATE"
        const val GROUP_PUBLIC = "GROUP_PUBLIC"
        const val GROUP_MEMBER = "GROUP_MEMBER"
    }
}

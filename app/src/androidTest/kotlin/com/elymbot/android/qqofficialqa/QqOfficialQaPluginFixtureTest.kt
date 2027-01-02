package com.elymbot.android.qqofficialqa

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.BuildConfig
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.data.ReplyDeliveryTargetKind
import com.elymbot.android.runtime.pluginpackage.AppHostManagementUiService
import com.elymbot.android.runtime.pluginpackage.OfficialPluginDistributionConfiguration
import com.elymbot.android.runtime.pluginpackage.PluginInstanceAvailability
import com.elymbot.android.runtime.pluginpackage.PluginPackageStager
import com.elymbot.android.runtime.pluginpackage.PluginPackageExpectation
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelRole
import com.elymbot.android.ui.ModelServiceDraft
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ExternalConversationKind
import com.elymbot.android.ui.PlatformAccountUiState
import com.elymbot.android.ui.ProbeStatus
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.ChatDisplayPart
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.ReplyMediaKind
import com.elymbot.core.contract.ReplyMediaSource
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/** Explicit device-only fixture. It uses the target app's manager and normal host ToolQuery path. */
@RunWith(AndroidJUnit4::class)
class QqOfficialQaPluginFixtureTest {
    @Test
    fun installSignedPackageForFormalPlatformUi(): Unit = runBlocking<Unit> {
        requireQaStage("install")
        val (context, application) = targetApplication()
        val fixture = readFixture(context)
        val manager = application.pluginRuntimeManagerForQa()
        restoreManager(manager, fixture.expectation)
        assertTrue("The isolated QA app already has plugin data", manager.statusSnapshot().isEmpty())

        val installed = manager.install(fixture.packageFile, fixture.expectation)
        assertTrue(installed.enabled)
        assertEquals(PluginInstanceAvailability.ACTIVE, installed.availability)
        assertTrue(manager.isActive(installed.installationIdentity))
        assertTrue(manager.isPlatformInstallation(installed.installationIdentity))
        assertQqToolRegistration(manager)
        publishPluginManagement(application)
        withTimeout(PLUGIN_UI_SYNC_TIMEOUT_MS) {
            application.uiService.pluginManagement.first { state ->
                state.installed.any { it.pluginId == PLUGIN_ID && it.enabled }
            }
        }
        Log.i(TAG, "INSTALL_READY")
    }

    @Test
    fun replaceSameVersionSignedPackageAndPreserveLogin(): Unit = runBlocking<Unit> {
        requireQaStage("replace")
        val expectedVersion = requireReplaceExpectedVersion()
        val expectedPackageSha256 = requireReplacePackageSha256()
        val (context, application) = targetApplication()
        val fixture = readFixture(context)
        check(fixture.expectation.version == expectedVersion) { "The replacement expectation version changed" }
        val actualPackageSha256 = sha256(fixture.packageFile)
        check(actualPackageSha256 == expectedPackageSha256) { "The replacement package SHA-256 did not match" }

        val manager = application.pluginRuntimeManagerForQa()
        restoreManager(manager, fixture.expectation)
        val existing = manager.statusSnapshot().singleOrNull { it.pluginId == PLUGIN_ID }
            ?: error("The signed QQ installation is missing")
        check(existing.publisherId == PUBLISHER_ID && existing.version == expectedVersion && existing.enabled) {
            "The existing QQ installation is not the enabled same-version candidate"
        }
        val previousIdentity = requireNotNull(existing.installationIdentity)
        check(manager.isActive(previousIdentity) && manager.isPlatformInstallation(previousIdentity)) {
            "The existing QQ runtime is not active"
        }
        val verifiedPrevious = manager.packageStagerForQa().verifyInstalledPackage(
            manager.installedPackageDirectoryForQa(PLUGIN_ID),
            fixture.expectation.copy(version = existing.version),
        )
        check(verifiedPrevious.manifest.pluginId == PLUGIN_ID &&
            verifiedPrevious.manifest.publisherId == PUBLISHER_ID && verifiedPrevious.manifest.version == expectedVersion
        ) { "The existing signed QQ package did not pass the production package verifier" }
        val stager = manager.packageStagerForQa()
        val stagedReplacement = stager.stage(fixture.packageFile, fixture.expectation)
        try {
            check(stagedReplacement.manifest.pluginId == PLUGIN_ID &&
                stagedReplacement.manifest.publisherId == PUBLISHER_ID &&
                stagedReplacement.manifest.version == expectedVersion
            ) { "The replacement package did not pass the production package verifier" }
        } finally {
            check(!stagedReplacement.directory.exists() || stagedReplacement.directory.deleteRecursively()) {
                "The temporary replacement verification stage could not be removed"
            }
        }
        val previousInstallationId = requireNotNull(manager.activeInstallationId(previousIdentity)) {
            "The existing QQ installation has no stable installation ID"
        }
        val previousOwnerBinding = requireNotNull(readPersistedOwnerBinding(context, previousInstallationId)) {
            "The existing QQ installation has no single persisted owner binding"
        }

        val replacement = manager.install(fixture.packageFile, fixture.expectation)
        assertEquals(PLUGIN_ID, replacement.pluginId)
        assertEquals(PUBLISHER_ID, replacement.publisherId)
        assertEquals(expectedVersion, replacement.version)
        assertTrue(replacement.enabled)
        assertEquals(PluginInstanceAvailability.ACTIVE, replacement.availability)
        check(replacement.installationIdentity != previousIdentity) { "The replacement runtime identity did not rotate" }
        assertTrue(manager.isActive(replacement.installationIdentity))
        assertTrue(manager.isPlatformInstallation(replacement.installationIdentity))
        assertQqToolRegistration(manager)
        assertEquals(
            previousInstallationId,
            manager.activeInstallationId(replacement.installationIdentity),
        )

        publishPluginManagement(application)
        withTimeout(PLUGIN_UI_SYNC_TIMEOUT_MS) {
            application.uiService.pluginManagement.first { state ->
                state.installed.singleOrNull { it.pluginId == PLUGIN_ID }?.let {
                    it.enabled && it.version == expectedVersion
                } == true
            }
        }
        val ui = application.uiService
        val connectedAccountId = restorePlatformThroughFormalEntryOnce(ui, manager, replacement.installationIdentity)
        val reconnectedOwnerBinding = runCatching {
            readPersistedOwnerBinding(context, previousInstallationId)
        }.getOrNull()
        if (reconnectedOwnerBinding != previousOwnerBinding || connectedAccountId != previousOwnerBinding.accountId) {
            stopPlatformAfterFailedResume(ui)
            error("The reconnected QQ connection does not match the original owner binding")
        }
        Log.i(TAG, "REPLACE_VERIFIED_CONNECTED_OWNER_BOUND")
    }

    @Test
    fun observeQqLifecycleThroughFormalUiOnly(): Unit = runBlocking<Unit> {
        requireQaStage("lifecycle")
        val (context, application) = targetApplication()
        val fixture = readFixture(context)
        val manager = application.pluginRuntimeManagerForQa()
        restoreManager(manager, fixture.expectation)
        val installation = manager.statusSnapshot().singleOrNull { it.pluginId == PLUGIN_ID }
            ?: error("The existing signed QQ installation is missing")
        check(installation.publisherId == PUBLISHER_ID && installation.version == PLUGIN_VERSION &&
            installation.enabled && installation.availability == PluginInstanceAvailability.ACTIVE
        ) { "Lifecycle QA requires the existing active signed QQ installation" }
        val runtimeIdentity = requireNotNull(installation.installationIdentity) {
            "The existing QQ installation has no runtime identity"
        }
        check(manager.isActive(runtimeIdentity) && manager.isPlatformInstallation(runtimeIdentity)) {
            "Lifecycle QA requires the existing active QQ platform handle"
        }
        val verifiedInstalled = manager.packageStagerForQa().verifyInstalledPackage(
            manager.installedPackageDirectoryForQa(PLUGIN_ID),
            fixture.expectation.copy(version = installation.version),
        )
        check(verifiedInstalled.manifest.pluginId == PLUGIN_ID &&
            verifiedInstalled.manifest.publisherId == PUBLISHER_ID && verifiedInstalled.manifest.version == PLUGIN_VERSION
        ) { "Lifecycle QA did not verify the current signed QQ package" }
        val stableInstallationId = requireNotNull(manager.activeInstallationId(runtimeIdentity)) {
            "The existing QQ installation has no stable installation ID"
        }
        val stableInstallation = ToolInstallationIdentity(PLUGIN_ID, stableInstallationId)
        val ownerBinding = withContext(Dispatchers.IO) {
            readPersistedOwnerBinding(context, stableInstallationId)
        } ?: error("Lifecycle QA requires the existing persisted QQ owner binding")
        assertQqToolRegistration(manager)
        publishPluginManagement(application)
        withTimeout(PLUGIN_UI_SYNC_TIMEOUT_MS) {
            application.uiService.pluginManagement.first { state ->
                state.installed.singleOrNull { it.pluginId == PLUGIN_ID }?.let {
                    it.enabled && it.version == PLUGIN_VERSION
                } == true
            }
        }

        val ui = application.uiService
        val mainSessionId = ensureQaMainSession(ui)
        context.startActivity(
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ) ?: error("The isolated QA app has no launcher activity"),
        )
        val runtimeState = requireNotNull(
            manager.withActivePluginHandle(
                pluginId = PLUGIN_ID,
                installationIdentity = runtimeIdentity,
                handleType = PlatformPluginHandle::class.java,
            ) { handle -> handle.state },
        ) { "The existing QQ platform handle is unavailable" }

        fun assertExistingInstallation() {
            check(manager.isActive(runtimeIdentity) && manager.isPlatformInstallation(runtimeIdentity) &&
                manager.activeInstallationId(runtimeIdentity) == stableInstallationId
            ) { "The QQ installation changed during lifecycle QA" }
            val current = manager.statusSnapshot().singleOrNull { it.pluginId == PLUGIN_ID }
            check(current?.installationIdentity == runtimeIdentity && current.enabled &&
                current.version == PLUGIN_VERSION && current.publisherId == PUBLISHER_ID &&
                current.availability == PluginInstanceAvailability.ACTIVE
            ) { "The installed QQ package changed during lifecycle QA" }
        }

        suspend fun assertOwnerBindingRetained() {
            val current = withContext(Dispatchers.IO) {
                readPersistedOwnerBinding(context, stableInstallationId)
            }
            check(current == ownerBinding) { "The persisted QQ owner binding changed during lifecycle QA" }
        }

        suspend fun assertConnectedOwner(state: com.elymbot.core.contract.PlatformRuntimeState) {
            check(state.phase == PlatformRuntimePhase.CONNECTED && state.accountId == ownerBinding.accountId) {
                "The QQ platform did not reconnect with the existing account"
            }
            assertExistingInstallation()
            assertOwnerBindingRetained()
            val current = requireCurrentQqSettings(ui, mainSessionId, stableInstallation, ownerBinding.accountId)
            check(current.runtime == state && current.ownerActorId == ownerBinding.actorId) {
                "The QQ UI account or owner did not match the persisted binding"
            }
        }

        suspend fun assertStoppedWithAccount(state: com.elymbot.core.contract.PlatformRuntimeState) {
            check(state.phase == PlatformRuntimePhase.STOPPED && state.accountId == ownerBinding.accountId) {
                "The formal QQ Stop did not retain the current local account"
            }
            assertExistingInstallation()
            assertOwnerBindingRetained()
        }

        Log.i(TAG, "WAITING_FOR_MANUAL_START")
        val initialState = withTimeout(LIFECYCLE_STAGE_TIMEOUT_MS) {
            runtimeState.first {
                it.phase in setOf(PlatformRuntimePhase.CONNECTED, PlatformRuntimePhase.WAITING_FOR_LOGIN)
            }
        }
        check(initialState.phase == PlatformRuntimePhase.CONNECTED && initialState.accountId == ownerBinding.accountId) {
            "Lifecycle QA requires the existing QQ login and will not continue into onboarding"
        }
        assertConnectedOwner(initialState)
        Log.i(TAG, "QQ_LIFECYCLE_INITIAL_CONNECTED_OWNER_BOUND")
        Log.i(TAG, "READY_FOR_QQ_LIFECYCLE_STOP")

        val firstStop = withTimeout(LIFECYCLE_STAGE_TIMEOUT_MS) {
            runtimeState.first { it.phase == PlatformRuntimePhase.STOPPED && it.accountId == ownerBinding.accountId }
        }
        assertStoppedWithAccount(firstStop)
        Log.i(TAG, "QQ_LIFECYCLE_STOP_VERIFIED")
        Log.i(TAG, "READY_FOR_QQ_LIFECYCLE_RECONNECT")

        val reconnected = withTimeout(LIFECYCLE_STAGE_TIMEOUT_MS) {
            runtimeState.first { it.phase == PlatformRuntimePhase.CONNECTED && it.accountId == ownerBinding.accountId }
        }
        assertConnectedOwner(reconnected)
        Log.i(TAG, "QQ_LIFECYCLE_RECONNECTED_OWNER_BOUND")
        Log.i(TAG, "READY_FOR_QQ_LIFECYCLE_FINAL_STOP")

        val finalStop = withTimeout(LIFECYCLE_STAGE_TIMEOUT_MS) {
            runtimeState.first { it.phase == PlatformRuntimePhase.STOPPED && it.accountId == ownerBinding.accountId }
        }
        assertStoppedWithAccount(finalStop)
        Log.i(TAG, "QQ_LIFECYCLE_FINAL_STOP_VERIFIED")
        Log.i(TAG, "READY_FOR_QQ_LIFECYCLE_LOCAL_EXIT")

        val loggedOut = withTimeout(LIFECYCLE_STAGE_TIMEOUT_MS) {
            runtimeState.first { it.phase == PlatformRuntimePhase.STOPPED && it.accountId == null }
        }
        assertExistingInstallation()
        check(loggedOut.phase == PlatformRuntimePhase.STOPPED && loggedOut.accountId == null) {
            "The formal QQ local exit did not clear the active runtime account"
        }
        val uiAfterLogout = requireNotNull(withTimeout(LIFECYCLE_STAGE_TIMEOUT_MS) {
            ui.platformAccountSettings(mainSessionId, PLUGIN_ID).first { current ->
                current?.installation == stableInstallation && current.runtime.phase == PlatformRuntimePhase.STOPPED &&
                    current.accountId == null && current.runtime.accountId == null
            }
        }) { "The QQ UI platform state disappeared after local exit" }
        check(uiAfterLogout.installation == stableInstallation && uiAfterLogout.accountId == null) {
            "The QQ platform UI did not reflect the local signed-out state"
        }
        Log.i(TAG, "QQ_LIFECYCLE_LOCAL_EXIT_VERIFIED")
    }

    /**
     * The tools stage runs private and group QA events. The group stage independently validates one
     * new native group @ with the existing owner, installation, and group policy. Both use only a
     * loopback synthetic model. Passive replies require explicit t04QqPassiveReply opt-in.
     */
    @Test
    fun authorizedPrivateAndGroupToolsUseSyntheticModel(): Unit = runBlocking<Unit> {
        val qaStage = requireQaStage(setOf("tools", "group"))
        val groupOnlyMode = qaStage == "group"
        val privateNonce = if (groupOnlyMode) null else requireMarkerNonce(PRIVATE_NONCE_ARGUMENT)
        val groupNonce = requireMarkerNonce(GROUP_NONCE_ARGUMENT)
        val passiveReplyEnabled = passiveReplyOptIn()
        check(privateNonce == null || privateNonce != groupNonce) { "Private and group QA markers must be independent" }
        check(!groupOnlyMode || passiveReplyEnabled) { "The group-only QA stage requires one passive Reply permit" }
        val privateMarker = privateNonce?.let { "$PRIVATE_MARKER_PREFIX$it" }
        val groupMarker = "$GROUP_MARKER_PREFIX$groupNonce"
        val privateReplyText = privateNonce?.let { "$PRIVATE_REPLY_PREFIX$it" }.orEmpty()
        val groupReplyText = "$GROUP_REPLY_PREFIX$groupNonce"
        val (context, application) = targetApplication()
        val fixture = readFixture(context)
        val manager = application.pluginRuntimeManagerForQa()
        restoreManager(manager, fixture.expectation)
        val existing = manager.statusSnapshot().singleOrNull { it.pluginId == PLUGIN_ID }
        val status = when {
            existing == null -> {
                check(!groupOnlyMode) { "The group-only QA stage requires the existing QQ installation" }
                check(manager.statusSnapshot().isEmpty()) { "The isolated QA app contains unrelated plugin state" }
                manager.install(fixture.packageFile, fixture.expectation)
            }
            else -> {
                check(existing.publisherId == PUBLISHER_ID && existing.version == PLUGIN_VERSION) {
                    "The isolated QA app has a different QQ plugin installation"
                }
                if (groupOnlyMode) {
                    check(existing.enabled && existing.availability == PluginInstanceAvailability.ACTIVE &&
                        manager.isActive(existing.installationIdentity)
                    ) { "The group-only QA stage requires the current QQ installation to remain active" }
                    existing
                } else {
                    manager.enable(PLUGIN_ID, fixture.expectation)
                }
            }
        }
        assertTrue(status.enabled)
        assertEquals(PluginInstanceAvailability.ACTIVE, status.availability)
        assertTrue(manager.isActive(status.installationIdentity))
        assertQqToolRegistration(manager)
        publishPluginManagement(application)
        withTimeout(PLUGIN_UI_SYNC_TIMEOUT_MS) {
            application.uiService.pluginManagement.first { state ->
                state.installed.any { it.pluginId == PLUGIN_ID && it.enabled }
            }
        }

        val ui = application.uiService
        val previous = ui.models.first()
        check(previous.text == null) { "The isolated QA app already has a selected text model" }
        val modelId = "qa41-${UUID.randomUUID()}"
        val serviceId = "qa41-${UUID.randomUUID()}"
        SyntheticToolModelServer(
            privateMarker,
            groupMarker,
            privateNonce ?: groupNonce,
            groupNonce,
            privateReplyText,
            groupReplyText,
            passiveReplyEnabled,
            groupOnlyMode,
        ).use { server ->
            var configured = false
            val executionSnapshots = Channel<Map<String, AgentExecutionSnapshot>>(Channel.UNLIMITED)
            val executionCollector = launch(Dispatchers.IO) {
                ui.executionSnapshots.collect { executionSnapshots.send(it) }
            }
            try {
                val mainSessionId = ensureQaMainSession(ui)
                val personaId = requireNotNull(
                    withTimeout(PRIVATE_STAGE_TIMEOUT_MS) { ui.activePersonaId.first { it != null } },
                )
                val stableInstallationId = requireNotNull(manager.activeInstallationId(status.installationIdentity)) {
                    "The active QQ installation has no stable installation ID"
                }
                val stableInstallation = ToolInstallationIdentity(PLUGIN_ID, stableInstallationId)
                val savedOwnerBinding = readPersistedOwnerBinding(context, stableInstallationId)
                val connectedOwnerAccountId = savedOwnerBinding?.let { ownerBinding ->
                    val accountId = restorePlatformThroughFormalEntryOnce(
                        ui,
                        manager,
                        status.installationIdentity,
                    )
                    val restoredOwnerBinding = runCatching {
                        readPersistedOwnerBinding(context, stableInstallationId)
                    }.getOrNull()
                    if (restoredOwnerBinding != ownerBinding || accountId != ownerBinding.accountId) {
                        stopPlatformAfterFailedResume(ui)
                        error("The restored QQ connection does not match the saved owner binding")
                    }
                    Log.i(TAG, "SAVED_QQ_OWNER_RESTORED")
                    accountId
                }
                if (groupOnlyMode) {
                    check(savedOwnerBinding != null && connectedOwnerAccountId == savedOwnerBinding.accountId) {
                        "The group-only QA stage requires the existing verified QQ owner binding"
                    }
                }
                val initialSessions = ui.sessions(personaId).first()
                val priorGroupSessionIds = initialSessions
                    .filter {
                        it.platformChannelId == PLUGIN_ID && it.externalConversationKind == ExternalConversationKind.GROUP
                    }
                    .mapTo(mutableSetOf()) { it.id }
                if (!groupOnlyMode) {
                    check(priorGroupSessionIds.isEmpty()) { "The isolated QA app already has group sessions" }
                }
                if (groupOnlyMode) {
                    check(priorGroupSessionIds.none { sessionId ->
                        ui.conversation(sessionId).first().messages.any { !it.assistant && groupMarker in it.text }
                    }) { "The current group marker already exists in the isolated QA app" }
                }
                val priorExecutionKeysBySession = ui.executionSnapshots.first().mapValues { (_, snapshot) ->
                    snapshot.executionKey
                }
                val expectedGroupSelection = if (groupOnlyMode) {
                    val accountId = requireNotNull(connectedOwnerAccountId)
                    val current = requireCurrentQqSettings(ui, mainSessionId, stableInstallation, accountId)
                    requireUniqueEnabledQqGroupMember(current).also {
                        assertNoPersistedGroupMarker(context, stableInstallationId, accountId, groupMarker)
                    }
                } else {
                    null
                }
                ui.saveModelService(
                    ModelServiceDraft(
                        id = serviceId,
                        provider = "OpenAI-compatible QA",
                        name = "T04.41 local synthetic model",
                        baseUrl = "http://127.0.0.1:${server.port}/v1",
                        modelId = modelId,
                    ),
                )
                configured = true
                ui.setModel(ModelRole.Text, ModelChoice(serviceId, modelId))
                context.startActivity(
                    context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    ) ?: error("The isolated QA app has no launcher activity"),
                )
                var privateToolVerified: Boolean? = null
                var privateTurnExecutionKey: AgentExecutionKey? = null
                if (groupOnlyMode) {
                    Log.i(TAG, "READY_FOR_GROUP_EVENT")
                } else {
                    Log.i(TAG, "READY_FOR_PRIVATE_EVENT")
                    server.awaitPrivateToolFlow()
                    check(server.privateInvalidArgumentsRejected) {
                        "The synthetic unsupported argument was not rejected before tool execution"
                    }
                    Log.i(TAG, "PRIVATE_INVALID_ARGUMENTS_REJECTED")
                    privateToolVerified = server.privateToolResultVerified
                    if (privateToolVerified == true) {
                        Log.i(TAG, "PRIVATE_TOOL_API_VERIFIED")
                    } else {
                        val failureClass = server.privateToolApiFailureClass?.uppercase() ?: "INVALID_RESPONSE"
                        Log.i(TAG, "PRIVATE_TOOL_API_FAILURE_$failureClass")
                    }
                    val privateReplySource = if (passiveReplyEnabled && privateToolVerified == true) {
                        requireCurrentPlatformReplySource(
                            ui, mainSessionId, requireNotNull(privateMarker), PlatformMessageScene.PRIVATE,
                        )
                    } else {
                        null
                    }
                    if (privateReplySource != null) {
                        verifyPrivateReplySource(
                            context,
                            manager,
                            status.installationIdentity,
                            stableInstallation,
                            mainSessionId,
                            privateReplySource,
                            connectedOwnerAccountId,
                            savedOwnerBinding,
                        )
                        server.authorizePrivatePassiveReply(privateReplySource)
                    }
                    server.awaitPrivateCompletion()
                    val privateTurn = awaitCompletedToolTurn(
                        executionSnapshots,
                        mainSessionId,
                        priorExecutionKeysBySession[mainSessionId]?.let { setOf(it) }.orEmpty(),
                        minimumToolCalls = if (privateReplySource != null) 4 else 3,
                        timeoutMs = PRIVATE_STAGE_TIMEOUT_MS,
                    )
                    privateTurnExecutionKey = privateTurn.executionKey
                    if (privateReplySource != null) {
                        check(server.privateReplyAccepted) { "The private passive reply was not durably accepted" }
                        awaitDeliveredPassiveReply(ui, mainSessionId, privateReplyText, privateReplySource.target)
                        Log.i(TAG, "PRIVATE_PASSIVE_REPLY_DELIVERED")
                    }
                    Log.i(TAG, "READY_FOR_GROUP_EVENT")
                }
                server.awaitGroupToolFlow()
                check(server.groupAccountReadDenied) { "The group account-read query was not denied by host policy" }
                Log.i(TAG, "GROUP_ACCOUNT_READ_UNAVAILABLE")
                val groupSession = awaitGroupSessionWithMarker(
                    ui,
                    personaId,
                    groupMarker,
                    priorGroupSessionIds,
                    allowExistingSession = groupOnlyMode,
                )
                val groupReplySource = if (passiveReplyEnabled) {
                    requireCurrentPlatformReplySource(ui, groupSession.id, groupMarker, PlatformMessageScene.GROUP)
                } else {
                    null
                }
                if (groupReplySource != null) {
                    val accountId = requireNotNull(connectedOwnerAccountId) {
                        "The QQ platform has no verified owner account for a group Reply"
                    }
                    val settings = requireCurrentQqSettings(ui, mainSessionId, stableInstallation, accountId)
                    val expectedModelInput = verifyGroupReplySource(
                        context,
                        manager,
                        status.installationIdentity,
                        stableInstallation,
                        groupSession,
                        groupReplySource,
                        accountId,
                        settings,
                        groupMarker,
                        expectedGroupSelection,
                    )
                    server.authorizeGroupPassiveReply(groupReplySource, expectedModelInput)
                }
                server.awaitGroupCompletion()
                awaitCompletedToolTurn(
                    executionSnapshots,
                    groupSession.id,
                    buildSet<AgentExecutionKey> {
                        priorExecutionKeysBySession[groupSession.id]?.let { add(it) }
                        privateTurnExecutionKey?.let { add(it) }
                    },
                    minimumToolCalls = if (groupReplySource != null) 2 else 1,
                    timeoutMs = GROUP_STAGE_TIMEOUT_MS,
                )
                if (groupReplySource != null) {
                    check(server.groupReplyAccepted) { "The group passive reply was not durably accepted" }
                    awaitDeliveredPassiveReply(ui, groupSession.id, groupReplyText, groupReplySource.target)
                    Log.i(TAG, "GROUP_PASSIVE_REPLY_DELIVERED")
                }
                if (!groupOnlyMode) {
                    check(privateToolVerified == true) {
                        "The private user-info API did not return validated data; no friend or retry was attempted"
                    }
                }
                Log.i(TAG, "GROUP_TOOL_FLOW_COMPLETE")
            } finally {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        if (configured) {
                            try {
                                ui.setModel(ModelRole.Text, null)
                            } finally {
                                ui.deleteModelService(serviceId)
                            }
                        }
                    }
                } finally {
                    executionCollector.cancel()
                    executionSnapshots.close()
                }
            }
        }
    }

    @Test
    fun authorizedPrivateCurrentMediaReplyUsesSyntheticModel(): Unit = runBlocking<Unit> {
        val historyImageMode = requireQaStage(setOf("media", "history-image")) == "history-image"
        val sampleNonce = requireMarkerNonce(MEDIA_NONCE_ARGUMENT)
        val historyCommandNonce = if (historyImageMode) requireMarkerNonce(HISTORY_MEDIA_COMMAND_NONCE_ARGUMENT) else null
        check(historyCommandNonce == null || historyCommandNonce != sampleNonce) {
            "The history-image command nonce must be different from the original-image sample nonce"
        }
        val mediaNonce = historyCommandNonce ?: sampleNonce
        val currentMarker = if (historyImageMode) null else "$MEDIA_MARKER_PREFIX$mediaNonce, please send this image back"
        val referenceName = mediaSampleDisplayName(sampleNonce)
        val referenceMarker = if (historyImageMode) null else {
            "$MEDIA_MARKER_PREFIX$mediaNonce, please send me the previous test image $referenceName"
        }
        val historyMarker = historyCommandNonce?.let { "$MEDIA_MARKER_PREFIX$it, please send me the previous image" }
        val replyText = "$MEDIA_REPLY_PREFIX$mediaNonce"
        val (context, application) = targetApplication()
        val fixture = readFixture(context)
        val manager = application.pluginRuntimeManagerForQa()
        restoreManager(manager, fixture.expectation)
        val status = manager.statusSnapshot().singleOrNull { it.pluginId == PLUGIN_ID }
            ?: error("The signed QQ installation is missing")
        check(status.publisherId == PUBLISHER_ID && status.version == PLUGIN_VERSION && status.enabled &&
            status.availability == PluginInstanceAvailability.ACTIVE && manager.isActive(status.installationIdentity) &&
            manager.isPlatformInstallation(status.installationIdentity)
        ) { "The active signed QQ platform installation is unavailable" }
        assertQqToolRegistration(manager)
        val stableInstallationId = requireNotNull(manager.activeInstallationId(status.installationIdentity)) {
            "The active QQ installation has no stable installation ID"
        }
        val stableInstallation = ToolInstallationIdentity(PLUGIN_ID, stableInstallationId)
        val savedOwnerBinding = requireNotNull(readPersistedOwnerBinding(context, stableInstallationId)) {
            "The active QQ installation has no persisted owner binding"
        }
        val ui = application.uiService
        val connectedAccountId = restorePlatformThroughFormalEntryOnce(ui, manager, status.installationIdentity)
        val restoredOwnerBinding = runCatching {
            readPersistedOwnerBinding(context, stableInstallationId)
        }.getOrNull()
        if (restoredOwnerBinding != savedOwnerBinding || connectedAccountId != savedOwnerBinding.accountId) {
            stopPlatformAfterFailedResume(ui)
            error("The active QQ connection does not match the saved owner binding")
        }

        val previous = ui.models.first()
        check(previous.text == null) { "The isolated QA app already has a selected text model" }
        val sample = if (historyImageMode) null else createQaMediaSample(context, sampleNonce)
        val expectedMediaSha256 = sample?.sha256 ?: sha256(createQaMediaPng(sampleNonce))
        val modelId = "qa41-media-${UUID.randomUUID()}"
        val serviceId = "qa41-media-${UUID.randomUUID()}"
        try {
            SyntheticMediaReplyModelServer(
                currentMarker = currentMarker,
                referenceMarker = referenceMarker,
                historyMarker = historyMarker,
                replyText = replyText,
                expectedMediaName = sample?.displayName,
                expectedMediaSha256 = expectedMediaSha256,
            ).use { server ->
                var configured = false
                val executionSnapshots = Channel<Map<String, AgentExecutionSnapshot>>(Channel.UNLIMITED)
                val executionCollector = launch(Dispatchers.IO) {
                    ui.executionSnapshots.collect { executionSnapshots.send(it) }
                }
                try {
                    val mainSessionId = requireNotNull(ui.mainSession.first()) {
                        "The isolated QA app has no existing main session"
                    }.id
                    val verifiedHistoryMessageId = if (historyImageMode) {
                        val initialHistoryMessageId = verifyLatestPrivateHistoryImage(
                            application,
                            context,
                            mainSessionId,
                            stableInstallation,
                            savedOwnerBinding,
                            sampleNonce,
                        )
                        Log.i(TAG, "PRIVATE_HISTORY_IMAGE_CANDIDATE_VERIFIED")
                        initialHistoryMessageId
                    } else {
                        null
                    }
                    val previousExecutionKeys = ui.executionSnapshots.first()[mainSessionId]
                        ?.let { setOf(it.executionKey) }.orEmpty()
                    val draft = ModelServiceDraft(
                        id = serviceId,
                        provider = "OpenAI-compatible QA",
                        name = "T04.41 local media synthetic model",
                        baseUrl = "http://127.0.0.1:${server.port}/v1",
                        modelId = modelId,
                    )
                    configured = true
                    ui.saveModelService(draft)
                    val localCapabilities = withTimeout(LOCAL_MODEL_PROBE_TIMEOUT_MS) {
                        ui.probeModel(draft).last()
                    }
                    check(localCapabilities.availability == ProbeStatus.Supported &&
                        localCapabilities.structuredToolCalls == ProbeStatus.Supported &&
                        localCapabilities.vision == ProbeStatus.Supported
                    ) { "The loopback-only synthetic model capability probe did not pass" }
                    ui.setModel(ModelRole.Text, ModelChoice(serviceId, modelId))
                    ui.setModel(ModelRole.Vision, ModelChoice(serviceId, modelId))
                    context.startActivity(
                        context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        ) ?: error("The isolated QA app has no launcher activity"),
                    )
                    if (historyImageMode) {
                        Log.i(TAG, "READY_FOR_PRIVATE_HISTORY_IMAGE_EVENT")
                    } else {
                        Log.i(TAG, "PRIVATE_MEDIA_SAMPLE_READY")
                        Log.i(TAG, "READY_FOR_PRIVATE_MEDIA_EVENT")
                    }
                    val sourceMarker = server.awaitValidatedMediaSource()
                    check(sourceMarker == historyMarker || (!historyImageMode && sourceMarker in setOf(currentMarker, referenceMarker))) {
                        "The current source did not exactly match this media stage"
                    }
                    val source = requireCurrentPlatformReplySource(
                        ui,
                        mainSessionId,
                        sourceMarker,
                        PlatformMessageScene.PRIVATE,
                    )
                    val sourceInbound = verifyPrivateReplySource(
                        context,
                        manager,
                        status.installationIdentity,
                        stableInstallation,
                        mainSessionId,
                        source,
                        connectedAccountId,
                        savedOwnerBinding,
                    )
                    if (historyImageMode) {
                        val exactHistoryMarker = requireNotNull(historyMarker)
                        check(sourceInbound.text == exactHistoryMarker && sourceInbound.referenceMessageId == null) {
                            "The current private source did not exactly match the fresh history-image command"
                        }
                        check(readPersistedInboundSegments(context, sourceInbound.id) ==
                            listOf(AgentMessageSegment.Text(exactHistoryMarker))
                        ) { "The current private inbound contained an image or another non-text segment" }
                        val currentAccountState = requireNotNull(withTimeout(REPLY_SOURCE_TIMEOUT_MS) {
                            ui.platformAccountSettings(mainSessionId, PLUGIN_ID).first { state ->
                                state != null && state.installation == stableInstallation &&
                                    state.accountId == connectedAccountId && state.runtime.phase == PlatformRuntimePhase.CONNECTED
                            }
                        }) { "The current connected QQ account state is unavailable" }
                        check(readPersistedOwnerBinding(context, stableInstallationId) == savedOwnerBinding &&
                            currentAccountState.installation == stableInstallation &&
                            currentAccountState.accountId == savedOwnerBinding.accountId &&
                            currentAccountState.runtime.phase == PlatformRuntimePhase.CONNECTED &&
                            manager.isActive(status.installationIdentity) && manager.isPlatformInstallation(status.installationIdentity) &&
                            manager.activeInstallationId(status.installationIdentity) == stableInstallationId
                        ) { "The authenticated private owner or QQ installation changed before Reply authorization" }
                        val finalHistoryMessageId = verifyLatestPrivateHistoryImage(
                            application,
                            context,
                            mainSessionId,
                            stableInstallation,
                            savedOwnerBinding,
                            sampleNonce,
                        )
                        check(finalHistoryMessageId == verifiedHistoryMessageId) {
                            "The unique latest private history image changed before Reply authorization"
                        }
                    }
                    server.authorizeMediaReply(sourceMarker)
                    server.awaitMediaReply()
                    check(server.mediaReplyAccepted) { "The host Reply tool did not accept the media submission" }
                    val turn = awaitCompletedToolTurn(
                        executionSnapshots,
                        mainSessionId,
                        previousExecutionKeys,
                        minimumToolCalls = 1,
                        timeoutMs = PRIVATE_STAGE_TIMEOUT_MS,
                    )
                    check(turn.toolCallCount == 1) { "The media-only synthetic turn made an unexpected tool call" }
                    awaitDeliveredPassiveReply(
                        ui,
                        mainSessionId,
                        replyText,
                        source.target,
                        requireMediaAttachment = true,
                    )
                    Log.i(TAG, if (historyImageMode) "PRIVATE_HISTORY_IMAGE_REPLY_DELIVERED" else "PRIVATE_MEDIA_REPLY_DELIVERED")
                } finally {
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            if (configured) {
                                try {
                                    ui.setModel(ModelRole.Text, null)
                                } finally {
                                    try {
                                        ui.setModel(ModelRole.Vision, previous.vision)
                                    } finally {
                                        ui.deleteModelService(serviceId)
                                    }
                                }
                            }
                        }
                    } finally {
                        executionCollector.cancel()
                        executionSnapshots.close()
                    }
                }
            }
        } finally {
            sample?.let { deleteQaMediaSample(context, it.file) }
        }
    }

    @Test
    fun removeOnlyQqOfficialQaInstallation(): Unit = runBlocking<Unit> {
        requireQaStage("cleanup")
        val (context, application) = targetApplication()
        val fixture = readFixture(context)
        val manager = application.pluginRuntimeManagerForQa()
        restoreManager(manager, fixture.expectation)
        val status = manager.statusSnapshot().singleOrNull { it.pluginId == PLUGIN_ID }
            ?: error("The QQ QA plugin is not installed")
        check(status.publisherId == PUBLISHER_ID && status.version == PLUGIN_VERSION) {
            "Refusing to remove a different QQ plugin installation"
        }
        if (manager.isActive(status.installationIdentity)) assertQqToolRegistration(manager)
        assertTrue(manager.uninstall(PLUGIN_ID, deleteData = true))
        assertTrue(manager.statusSnapshot().none { it.pluginId == PLUGIN_ID })
        publishPluginManagement(application)
        val fixtureDirectory = File(context.cacheDir, FIXTURE_DIRECTORY)
        if (fixtureDirectory.exists()) assertTrue(fixtureDirectory.deleteRecursively())
        val mediaDirectory = File(context.cacheDir, MEDIA_SAMPLE_DIRECTORY)
        if (mediaDirectory.exists()) assertTrue(mediaDirectory.deleteRecursively())
        Log.i(TAG, "CLEANUP_COMPLETE")
    }

    private fun requireQaStage(expected: String): String = requireQaStage(setOf(expected))

    private fun requireQaStage(expected: Set<String>): String {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val stage = InstrumentationRegistry.getArguments().getString(QA_STAGE_ARGUMENT)
        assumeTrue(
            "T04.41 QA is opt-in and requires an explicit stage",
            stage != null && stage in expected,
        )
        assertEquals(ISOLATED_APPLICATION_ID, instrumentation.targetContext.packageName)
        assertTrue(BuildConfig.DEBUG)
        assertEquals("alpha", BuildConfig.RELEASE_CHANNEL)
        return requireNotNull(stage)
    }

    private fun requireMarkerNonce(argument: String): String {
        val value = requireNotNull(InstrumentationRegistry.getArguments().getString(argument)) {
            "The opt-in stage requires a per-run marker nonce"
        }
        check(MARKER_NONCE_PATTERN.matches(value)) { "The tool marker nonce is invalid" }
        return value
    }

    private fun requireReplaceExpectedVersion(): String {
        val value = requireNotNull(InstrumentationRegistry.getArguments().getString(REPLACE_VERSION_ARGUMENT)) {
            "The replacement stage requires an explicit same-version expectation"
        }
        check(value == PLUGIN_VERSION) { "The replacement expectation cannot change or downgrade the installed version" }
        return value
    }

    private fun requireReplacePackageSha256(): String {
        val value = requireNotNull(InstrumentationRegistry.getArguments().getString(REPLACE_PACKAGE_SHA256_ARGUMENT)) {
            "The replacement stage requires an explicit signed-package SHA-256"
        }
        check(PACKAGE_SHA256_PATTERN.matches(value)) { "The replacement package SHA-256 is invalid" }
        return value.uppercase()
    }

    private fun sha256(file: File): String = sha256(file.readBytes())

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    private fun mediaSampleDisplayName(nonce: String) = "T04-41-QA-$nonce.png"

    private data class QaMediaSample(val file: File, val displayName: String, val sha256: String)

    private fun createQaMediaSample(context: android.content.Context, nonce: String): QaMediaSample {
        val cacheRoot = context.cacheDir.canonicalFile
        val directory = File(cacheRoot, MEDIA_SAMPLE_DIRECTORY).canonicalFile
        check(directory.parentFile == cacheRoot) { "The QA media sample directory escaped app cache" }
        val directoryCreated = if (!directory.exists()) {
            check(directory.mkdirs()) { "The QA media sample directory could not be created" }
            true
        } else {
            false
        }
        check(directory.isDirectory) { "The QA media sample path is not a directory" }
        val file = File(directory, mediaSampleDisplayName(nonce)).canonicalFile
        check(file.parentFile == directory && !file.exists()) { "The QA media sample already exists or is invalid" }
        try {
            val bytes = createQaMediaPng(nonce)
            file.writeBytes(bytes)
            return QaMediaSample(file, file.name, sha256(bytes))
        } catch (failure: Throwable) {
            runCatching { if (file.exists()) file.delete() }
            if (directoryCreated) {
                runCatching {
                    if (directory.isDirectory && directory.list().isNullOrEmpty()) directory.delete()
                }
            }
            throw failure
        }
    }

    private fun createQaMediaPng(nonce: String): ByteArray {
        val nonceDigest = MessageDigest.getInstance("SHA-256").digest(nonce.toByteArray(StandardCharsets.UTF_8))
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        try {
            val colors = intArrayOf(0xFFE53935.toInt(), 0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFFDD835.toInt())
            for (y in 0 until 64) {
                for (x in 0 until 96) {
                    val color = if (x < 72) {
                        val quadrant = (if (y < 32) 0 else 2) + if (x < 36) 0 else 1
                        colors[quadrant]
                    } else {
                        val column = (x - 72) / 3
                        val row = y / 8
                        val bitIndex = row * 8 + column
                        val bit = (nonceDigest[bitIndex / 8].toInt() ushr (bitIndex % 8)) and 1
                        if (bit == 1) 0xFF111111.toInt() else 0xFFF8F8F8.toInt()
                    }
                    bitmap.setPixel(x, y, color)
                }
            }
            return ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    "The QA media sample could not be encoded"
                }
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun deleteQaMediaSample(context: android.content.Context, file: File) {
        val directory = File(context.cacheDir.canonicalFile, MEDIA_SAMPLE_DIRECTORY).canonicalFile
        val sample = file.canonicalFile
        check(sample.parentFile == directory) { "The QA media sample cleanup target is invalid" }
        if (sample.exists()) check(sample.delete()) { "The QA media sample could not be removed" }
        if (directory.isDirectory && directory.list().isNullOrEmpty()) {
            check(directory.delete()) { "The empty QA media sample directory could not be removed" }
        }
    }

    private fun passiveReplyOptIn(): Boolean {
        val value = InstrumentationRegistry.getArguments().getString(PASSIVE_REPLY_ARGUMENT)
        return when (value) {
            null -> false
            PASSIVE_REPLY_MODE -> true
            else -> error("The passive reply opt-in value is invalid")
        }
    }

    private suspend fun requireCurrentPlatformReplySource(
        ui: ElymBotUiService,
        sessionId: String,
        marker: String,
        expectedScene: PlatformMessageScene,
    ): VerifiedReplySource {
        val conversation = withTimeout(REPLY_SOURCE_TIMEOUT_MS) {
            ui.conversation(sessionId).first { state ->
                state.messages.count { !it.assistant && marker in it.text } == 1
            }
        }
        val inbound = conversation.messages.single { !it.assistant && marker in it.text }
        val target = withTimeout(REPLY_SOURCE_TIMEOUT_MS) {
            while (true) {
                ui.manualReplyTarget(sessionId, inbound.id).first()?.let { return@withTimeout it }
                delay(REPLY_TARGET_POLL_MS)
            }
            error("The current platform inbound has no authorized reply target")
        }
        check(target.route.channelId == PLUGIN_ID && target.route.scene == expectedScene &&
            target.route.conversationId.isNotBlank() && target.route.installationIdentity?.pluginId == PLUGIN_ID
        ) { "The current platform inbound did not match the expected QQ source" }
        return VerifiedReplySource(inbound.id, target)
    }

    private fun verifyPrivateReplySource(
        context: android.content.Context,
        manager: PluginRuntimeManager,
        runtimeInstallation: ToolInstallationIdentity,
        stableInstallation: ToolInstallationIdentity,
        sessionId: String,
        source: VerifiedReplySource,
        connectedAccountId: String?,
        savedOwnerBinding: PersistedOwnerBinding?,
    ): PersistedPlatformInboundRecord {
        val owner = requireNotNull(savedOwnerBinding) { "The QQ owner binding is unavailable for a private Reply" }
        val accountId = requireNotNull(connectedAccountId) { "The QQ account is not authenticated for a private Reply" }
        val inbound = requireCurrentPersistedReplyInbound(
            context,
            manager,
            runtimeInstallation,
            stableInstallation,
            sessionId,
            source,
        )
        val route = source.target.route
        check(route.scene == PlatformMessageScene.PRIVATE &&
            accountId == owner.accountId &&
            inbound.historyVisibility == PlatformHistoryVisibility.PRIVATE.name &&
            inbound.accountId == owner.accountId &&
            inbound.actorId == owner.actorId &&
            inbound.conversationId == owner.conversationId &&
            route.accountId == owner.accountId &&
            route.conversationId == owner.conversationId &&
            (route.actorId == null || route.actorId == owner.actorId)
        ) { "The current private Reply source does not match the authenticated QQ owner" }
        return inbound
    }

    private suspend fun verifyLatestPrivateHistoryImage(
        application: ElymBotApplication,
        context: android.content.Context,
        sessionId: String,
        stableInstallation: ToolInstallationIdentity,
        owner: PersistedOwnerBinding,
        sampleNonce: String,
    ): String {
        val repository = application.dataRepositoryForQa()
        val inboxId = readLatestPrivateImageInboxId(context, sessionId, stableInstallation, owner)
        val candidate = repository.historyStore.message(sessionId, stablePlatformInboundMessageId(inboxId))
            ?: error("The latest private owner image has no JSONL projection")
        check(candidate.sessionId == sessionId && candidate.role == "USER" && candidate.historyVisible &&
            historyMessageMatchesOwner(candidate, stableInstallation, owner) && candidate.attachments.size == 1
        ) {
            "The latest private owner image is not a unique one-attachment history item"
        }
        val inbound = readPersistedReplyInbound(context, sessionId, candidate.id)
        check(inbound.pluginId == PLUGIN_ID && inbound.channelId == PLUGIN_ID &&
            inbound.installationInstanceId == stableInstallation.instanceId &&
            inbound.accountId == owner.accountId && inbound.actorId == owner.actorId &&
            inbound.conversationId == owner.conversationId && inbound.sessionId == sessionId &&
            inbound.processing == PlatformInboundProcessing.TRIGGER_AGENT.name &&
            inbound.historyVisibility == PlatformHistoryVisibility.PRIVATE.name &&
            inbound.targetChannelId == PLUGIN_ID && inbound.targetConversationId == owner.conversationId &&
            inbound.targetAccountId == owner.accountId &&
            (inbound.targetActorId == null || inbound.targetActorId == owner.actorId) &&
            inbound.referenceMessageId == null && inbound.visibilityScopeId == candidate.visibilityScopeId
        ) { "The latest private history image did not map to the bound owner inbound" }

        val imageSegments = repository.database.platformRouteDao().inboundSegments(inbound.id)
            .filter { segment -> segment.kind == "IMAGE" }
        check(imageSegments.size == 1 && imageSegments.single().projectionStatus == "IMAGE_READY") {
            "The original private image did not have one ready inbound segment"
        }
        val segment = imageSegments.single()
        val attachment = candidate.attachments.single()
        val privatePath = attachment.privatePath
        val byteSize = requireNotNull(segment.byteSize) { "The original private image size is unavailable" }
        val mediaType = requireNotNull(segment.mediaType) { "The original private image type is unavailable" }
        check(byteSize in 1..HISTORY_IMAGE_MAX_BYTES && attachment.mediaType.startsWith("image/", ignoreCase = true) &&
            attachment.id == "${inbound.id}:${segment.segmentIndex}" &&
            (segment.privatePath == null || segment.privatePath == privatePath) &&
            attachment.mediaType == mediaType && attachment.byteSize == byteSize
        ) { "The private inbound image did not map one-to-one to the JSONL attachment" }
        check(repository.assets.isAvailable(privatePath)) { "The original private image asset is unavailable" }
        val digest = MessageDigest.getInstance("SHA-256")
        var actualByteCount = 0L
        repository.assets.withAssetInput(privatePath, HISTORY_IMAGE_MAX_BYTES) { input ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                actualByteCount += count
                digest.update(buffer, 0, count)
            }
        }
        val expectedDigest = sha256(createQaMediaPng(sampleNonce))
        val actualDigest = digest.digest().joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        check(actualByteCount == byteSize && actualDigest == expectedDigest) {
            "The unique private history image did not match the deterministic QA sample bytes"
        }
        return candidate.id
    }

    private fun readLatestPrivateImageInboxId(
        context: android.content.Context,
        sessionId: String,
        stableInstallation: ToolInstallationIdentity,
        owner: PersistedOwnerBinding,
    ): String {
        val databaseFile = context.getDatabasePath("elymbot.db")
        check(databaseFile.isFile) { "The isolated QA platform database is unavailable" }
        val database = SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            return database.rawQuery(
                "SELECT i.id FROM platform_inbound_inbox i " +
                    "JOIN platform_inbound_segments s ON s.inboxId = i.id " +
                    "WHERE i.sessionId = ? AND i.pluginId = ? AND i.channelId = ? AND i.installationInstanceId = ? " +
                    "AND i.accountId = ? AND i.conversationId = ? AND i.actorId = ? AND i.processing = ? " +
                    "AND i.historyVisibility = ? AND i.referenceMessageId IS NULL " +
                    "AND s.kind = 'IMAGE' AND s.projectionStatus = 'IMAGE_READY' " +
                    "ORDER BY i.rowid DESC LIMIT 1",
                arrayOf(
                    sessionId,
                    stableInstallation.pluginId,
                    PLUGIN_ID,
                    stableInstallation.instanceId,
                    owner.accountId,
                    owner.conversationId,
                    owner.actorId,
                    PlatformInboundProcessing.TRIGGER_AGENT.name,
                    PlatformHistoryVisibility.PRIVATE.name,
                ),
            ).use { cursor ->
                check(cursor.moveToFirst()) { "No prior private owner image is available in this session" }
                cursor.getString(0)
            }
        } finally {
            database.close()
        }
    }

    private fun historyMessageMatchesOwner(
        message: SessionHistoryMessage,
        stableInstallation: ToolInstallationIdentity,
        owner: PersistedOwnerBinding,
    ): Boolean {
        val normalized = message.normalizedMessageJson ?: return false
        val origin = runCatching { JSONObject(normalized).optJSONObject("origin") }.getOrNull() ?: return false
        val installation = origin.optJSONObject("installation") ?: return false
        return origin.optString("channel") == PLUGIN_ID &&
            origin.optString("conversation") == owner.conversationId &&
            origin.optString("account") == owner.accountId &&
            origin.optString("actor") == owner.actorId &&
            origin.optString("scene") == PlatformMessageScene.PRIVATE.name &&
            installation.optString("plugin") == stableInstallation.pluginId &&
            installation.optString("instance") == stableInstallation.instanceId
    }

    private suspend fun requireCurrentQqSettings(
        ui: ElymBotUiService,
        mainSessionId: String,
        stableInstallation: ToolInstallationIdentity,
        accountId: String,
    ): PlatformAccountUiState {
        val state = withTimeout(REPLY_SOURCE_TIMEOUT_MS) {
            ui.platformAccountSettings(mainSessionId, PLUGIN_ID).first { candidate ->
                candidate != null && candidate.installation == stableInstallation && candidate.accountId == accountId &&
                    candidate.runtime.phase == PlatformRuntimePhase.CONNECTED && candidate.policy != null
            }
        }
        val current = requireNotNull(state) { "The current QQ account policy is unavailable" }
        check(current.installation == stableInstallation && current.accountId == accountId &&
            current.runtime.phase == PlatformRuntimePhase.CONNECTED && current.policy != null
        ) {
            "The current QQ account policy is not attached to the authenticated installation and account"
        }
        return current
    }

    private fun requireUniqueEnabledQqGroupMember(accountSettings: PlatformAccountUiState): QqGroupReplySelection {
        val rules = requireNotNull(accountSettings.policy) {
            "The current QQ account policy is unavailable for group QA"
        }.settings.rules
        val enabledGroups = rules.groupRules.filterValues { it.enabled }
        check(enabledGroups.size == 1) { "The current QQ policy must enable exactly one group for group QA" }
        val groupId = enabledGroups.keys.single()
        val memberId = enabledGroups.getValue(groupId).memberIds?.singleOrNull()
            ?: error("The current QQ group policy must select exactly one member for group QA")
        check(groupId.isNotBlank() && memberId.isNotBlank()) {
            "The current QQ group policy contains an invalid group or member selection"
        }
        return QqGroupReplySelection(groupId, memberId)
    }

    private suspend fun awaitGroupSessionWithMarker(
        ui: ElymBotUiService,
        personaId: String,
        marker: String,
        priorGroupSessionIds: Set<String>,
        allowExistingSession: Boolean,
    ): com.elymbot.android.ui.ConversationSummary = withTimeout(GROUP_STAGE_TIMEOUT_MS) {
        while (true) {
            val groupSessions = ui.sessions(personaId).first().filter {
                it.platformChannelId == PLUGIN_ID && it.externalConversationKind == ExternalConversationKind.GROUP
            }
            val matches = groupSessions.mapNotNull { session ->
                val count = ui.conversation(session.id).first().messages.count { !it.assistant && marker in it.text }
                check(count <= 1) { "The current group marker appeared more than once in one session" }
                session.takeIf { count == 1 }
            }
            check(matches.size <= 1) { "The current group marker appeared in multiple QQ group sessions" }
            matches.singleOrNull()?.let { session ->
                check(allowExistingSession || session.id !in priorGroupSessionIds) {
                    "The current group marker did not create its isolated QA session"
                }
                return@withTimeout session
            }
            delay(REPLY_TARGET_POLL_MS)
        }
        error("The current group marker did not reach a QQ group session")
    }

    private fun verifyGroupReplySource(
        context: android.content.Context,
        manager: PluginRuntimeManager,
        runtimeInstallation: ToolInstallationIdentity,
        stableInstallation: ToolInstallationIdentity,
        groupSession: com.elymbot.android.ui.ConversationSummary,
        source: VerifiedReplySource,
        connectedAccountId: String,
        accountSettings: PlatformAccountUiState,
        expectedMarker: String,
        expectedSelection: QqGroupReplySelection?,
    ): String {
        val sessionId = groupSession.id
        val inbound = requireCurrentPersistedReplyInbound(
            context,
            manager,
            runtimeInstallation,
            stableInstallation,
            sessionId,
            source,
        )
        val route = source.target.route
        check(groupSession.platformChannelId == PLUGIN_ID &&
            groupSession.externalConversationKind == ExternalConversationKind.GROUP &&
            groupSession.externalConversationId == inbound.routeScopeId &&
            route.scene == PlatformMessageScene.GROUP && route.actorId == null &&
            route.accountId == connectedAccountId && inbound.accountId == connectedAccountId &&
            inbound.historyVisibility == PlatformHistoryVisibility.GROUP_MEMBER.name &&
            accountSettings.installation == stableInstallation && accountSettings.accountId == connectedAccountId &&
            accountSettings.runtime.phase == PlatformRuntimePhase.CONNECTED
        ) { "The group Reply is not scoped to this authenticated group's private session" }
        val groupId = route.conversationId
        val actorId = inbound.actorId
        check(groupId.isNotBlank() && inbound.conversationId == route.conversationId && actorId.isNotBlank()
        ) { "The current group @ did not match the unique QQ group conversation" }
        val selection = requireUniqueEnabledQqGroupMember(accountSettings)
        check(selection.groupId == groupId && selection.memberId == actorId) {
            "The current QQ group policy does not uniquely select the original inbound member"
        }
        check(expectedSelection == null || expectedSelection == selection) {
            "The approved QQ group or member changed during this QA round"
        }
        check(inbound.text.trim() == expectedMarker) {
            "The original QQ group message did not contain exactly this round's marker"
        }
        return requirePersistedQqGroupModelInput(context, inbound, connectedAccountId, expectedMarker)
    }

    private fun requirePersistedQqGroupModelInput(
        context: android.content.Context,
        inbound: PersistedPlatformInboundRecord,
        accountId: String,
        marker: String,
    ): String {
        val segments = readPersistedInboundSegments(context, inbound.id)
        val selfMention = segments.firstOrNull() as? AgentMessageSegment.Mention
        check(selfMention != null && selfMention.accountId == accountId && !selfMention.all &&
            segments.count { it is AgentMessageSegment.Mention && it.accountId == accountId } == 1
        ) { "The original QQ group event did not contain one leading structured self-mention" }
        val mention = requireNotNull(selfMention)
        val textSegments = segments.drop(1).map { segment ->
            segment as? AgentMessageSegment.Text
                ?: error("The original QQ group event contained unsupported content beside its marker")
        }
        val body = textSegments.joinToString("") { it.value }
        check(body == inbound.text && body.trim() == marker) {
            "The original QQ group body did not contain only this round's marker"
        }
        val mentionText = mention.displayName?.trim()?.takeIf { it.isNotEmpty() && accountId !in it }
            ?.let { "@$it" } ?: SELF_MENTION_FALLBACK
        return (mentionText + body).trim()
    }

    private fun readPersistedInboundSegments(
        context: android.content.Context,
        inboxId: String,
    ): List<AgentMessageSegment> {
        val databaseFile = context.getDatabasePath("elymbot.db")
        check(databaseFile.isFile) { "The isolated QA platform database is unavailable" }
        val database = SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            return database.rawQuery(
                "SELECT kind, textValue FROM platform_inbound_segments WHERE inboxId = ? ORDER BY segmentIndex",
                arrayOf(inboxId),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val kind = cursor.getString(0)
                        val value = if (cursor.isNull(1)) null else cursor.getString(1)
                        add(
                            when (kind) {
                                "TEXT" -> AgentMessageSegment.Text(requireNotNull(value))
                                else -> value?.let {
                                    AgentMessageJson.decodeSegment(Json.parseToJsonElement(it).jsonObject)
                                } ?: AgentMessageSegment.Unknown("missing")
                            },
                        )
                    }
                }
            }
        } finally {
            database.close()
        }
    }

    private fun requireCurrentPersistedReplyInbound(
        context: android.content.Context,
        manager: PluginRuntimeManager,
        runtimeInstallation: ToolInstallationIdentity,
        stableInstallation: ToolInstallationIdentity,
        sessionId: String,
        source: VerifiedReplySource,
    ): PersistedPlatformInboundRecord {
        check(runtimeInstallation.pluginId == PLUGIN_ID && stableInstallation.pluginId == PLUGIN_ID &&
            manager.isActive(runtimeInstallation) && manager.isPlatformInstallation(runtimeInstallation) &&
            manager.activeInstallationId(runtimeInstallation) == stableInstallation.instanceId
        ) { "The verified QQ runtime is not the current active platform installation" }
        val route = source.target.route
        check(route.channelId == PLUGIN_ID && route.installationIdentity == stableInstallation &&
            !route.conversationId.isBlank() && !route.accountId.isNullOrBlank()
        ) { "The Reply target did not use the stable active QQ installation" }
        val inbound = readPersistedReplyInbound(context, sessionId, source.inboundMessageId)
        check(inbound.sessionId == sessionId && inbound.pluginId == PLUGIN_ID &&
            inbound.installationInstanceId == stableInstallation.instanceId && inbound.channelId == route.channelId &&
            inbound.accountId == route.accountId && inbound.processing == PlatformInboundProcessing.TRIGGER_AGENT.name &&
            inbound.targetChannelId == route.channelId && inbound.targetConversationId == route.conversationId &&
            inbound.targetAccountId == route.accountId && inbound.targetActorId.orEmpty() == route.actorId.orEmpty()
        ) { "The Reply target did not match the exact persisted platform inbound" }
        return inbound
    }

    private fun readPersistedReplyInbound(
        context: android.content.Context,
        sessionId: String,
        historyMessageId: String,
    ): PersistedPlatformInboundRecord {
        val databaseFile = context.getDatabasePath("elymbot.db")
        check(databaseFile.isFile) { "The isolated QA platform database is unavailable" }
        val database = SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            return database.rawQuery(
                "SELECT id, pluginId, installationInstanceId, channelId, accountId, conversationId, actorId, sessionId, " +
                    "processing, historyVisibility, targetChannelId, targetConversationId, targetAccountId, targetActorId, routeScopeId, text, " +
                    "referenceMessageId, visibilityScopeId " +
                    "FROM platform_inbound_inbox WHERE sessionId = ? AND pluginId = ? AND processing = ?",
                arrayOf(sessionId, PLUGIN_ID, PlatformInboundProcessing.TRIGGER_AGENT.name),
            ).use { cursor ->
                val matches = buildList {
                    while (cursor.moveToNext()) {
                        val inboxId = cursor.getString(0)
                        if (stablePlatformInboundMessageId(inboxId) != historyMessageId) continue
                        fun nullableString(column: Int): String? =
                            if (cursor.isNull(column)) null else cursor.getString(column)
                        add(
                            PersistedPlatformInboundRecord(
                                id = inboxId,
                                pluginId = cursor.getString(1),
                                installationInstanceId = cursor.getString(2),
                                channelId = cursor.getString(3),
                                accountId = cursor.getString(4),
                                conversationId = cursor.getString(5),
                                actorId = cursor.getString(6),
                                sessionId = cursor.getString(7),
                                processing = cursor.getString(8),
                                historyVisibility = cursor.getString(9),
                                targetChannelId = nullableString(10),
                                targetConversationId = nullableString(11),
                                targetAccountId = nullableString(12),
                                targetActorId = nullableString(13),
                                routeScopeId = nullableString(14),
                                text = cursor.getString(15),
                                referenceMessageId = nullableString(16),
                                visibilityScopeId = nullableString(17),
                            ),
                        )
                    }
                }
                check(matches.size == 1) { "The current Reply source did not map to one persisted platform inbound" }
                matches.single()
            }
        } finally {
            database.close()
        }
    }

    private fun assertNoPersistedGroupMarker(
        context: android.content.Context,
        installationId: String,
        accountId: String,
        marker: String,
    ) {
        val databaseFile = context.getDatabasePath("elymbot.db")
        check(databaseFile.isFile) { "The isolated QA platform database is unavailable" }
        val database = SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val existing = database.rawQuery(
                "SELECT text FROM platform_inbound_inbox WHERE pluginId = ? AND installationInstanceId = ? " +
                    "AND accountId = ? AND processing = ? AND historyVisibility = ?",
                arrayOf(
                    PLUGIN_ID,
                    installationId,
                    accountId,
                    PlatformInboundProcessing.TRIGGER_AGENT.name,
                    PlatformHistoryVisibility.GROUP_MEMBER.name,
                ),
            ).use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(0).trim() == marker) found = true
                }
                found
            }
            check(!existing) { "The current group marker already has a persisted QQ inbound" }
        } finally {
            database.close()
        }
    }

    private fun stablePlatformInboundMessageId(inboxId: String): String =
        UUID.nameUUIDFromBytes("elymbot-history:platform-inbound:$inboxId".toByteArray(StandardCharsets.UTF_8)).toString()

    private suspend fun awaitDeliveredPassiveReply(
        ui: ElymBotUiService,
        sessionId: String,
        replyText: String,
        expectedTarget: MessageReference,
        requireMediaAttachment: Boolean = false,
    ) {
        val conversation = withTimeout(REPLY_DELIVERY_TIMEOUT_MS) {
            ui.conversation(sessionId).first { state ->
                state.messages.any { message ->
                    message.assistant && message.text == replyText &&
                        message.deliveryTargets.any { it.status == com.elymbot.android.ui.ChatDeliveryStatus.Delivered }
                }
            }
        }
        val replyMessages = conversation.messages.filter { it.assistant && it.text == replyText }
        check(replyMessages.size == 1) { "The passive reply did not produce exactly one transcript message" }
        if (requireMediaAttachment) {
            check(replyMessages.single().parts.filterIsInstance<ChatDisplayPart.Attachment>().size == 1) {
                "The passive media reply did not project exactly one attachment"
            }
        }
        val targets = replyMessages.single().deliveryTargets
        check(targets.size == 1) { "The passive reply did not have exactly one delivery target" }
        val receipt = targets.single()
        check(receipt.kind == ReplyDeliveryTargetKind.PLATFORM.name &&
            receipt.status == com.elymbot.android.ui.ChatDeliveryStatus.Delivered && !receipt.manual && !receipt.retryable &&
            receipt.channelId == expectedTarget.route.channelId &&
            receipt.conversationId == expectedTarget.route.conversationId &&
            receipt.accountId == expectedTarget.route.accountId
        ) { "The passive reply did not receive a delivered receipt for its original platform target" }
    }

    private data class VerifiedReplySource(val inboundMessageId: String, val target: MessageReference)

    private data class QqGroupReplySelection(val groupId: String, val memberId: String)

    private data class PersistedPlatformInboundRecord(
        val id: String,
        val pluginId: String,
        val installationInstanceId: String,
        val channelId: String,
        val accountId: String,
        val conversationId: String,
        val actorId: String,
        val sessionId: String,
        val processing: String,
        val historyVisibility: String,
        val targetChannelId: String?,
        val targetConversationId: String?,
        val targetAccountId: String?,
        val targetActorId: String?,
        val routeScopeId: String?,
        val text: String,
        val referenceMessageId: String?,
        val visibilityScopeId: String?,
    )

    private suspend fun ensureQaMainSession(ui: ElymBotUiService): String {
        ui.mainSession.first()?.let { return it.id }
        check(ui.personas.first().isEmpty()) {
            "The isolated QA app has personas without a main session"
        }
        val personaId = UUID.randomUUID().toString()
        ui.savePersona(
            PersonaCard(
                id = personaId,
                name = "T04.41 QA",
                description = "",
                prompt = "",
            ),
            makeGlobal = true,
            createMissingTags = false,
        )
        return requireNotNull(
            withTimeout(PRIVATE_STAGE_TIMEOUT_MS) { ui.mainSession.first { it?.personaId == personaId } },
        ).id
    }

    private fun targetApplication(): Pair<android.content.Context, ElymBotApplication> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val application = context.applicationContext as? ElymBotApplication
            ?: error("The target application is not ElymBot")
        return context to application
    }

    private fun readFixture(context: android.content.Context): Fixture {
        val directory = File(context.cacheDir, FIXTURE_DIRECTORY).canonicalFile
        val packageFile = File(directory, "$PLUGIN_ID.elymbot-plugin").canonicalFile
        val publicKeyFile = File(directory, "publisher.der").canonicalFile
        check(packageFile.parentFile == directory && packageFile.isFile && packageFile.length() in 1..MAX_PACKAGE_BYTES) {
            "Missing or invalid QQ QA package"
        }
        check(publicKeyFile.parentFile == directory && publicKeyFile.isFile && publicKeyFile.length() in 1..MAX_PUBLIC_KEY_BYTES) {
            "Missing or invalid QQ QA publisher key"
        }
        val encodedKey = publicKeyFile.readBytes()
        val keySha256 = MessageDigest.getInstance("SHA-256").digest(encodedKey)
            .joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        check(keySha256 == TRUSTED_PUBLISHER_DER_SHA256) { "QQ QA publisher key fingerprint did not match" }
        val trustedKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encodedKey))
        val compatibleAbis = Build.SUPPORTED_ABIS.toSet().intersect(setOf("arm64-v8a"))
        check(compatibleAbis.isNotEmpty()) { "The signed QQ package ABI is unavailable on this Android device" }
        return Fixture(
            packageFile = packageFile,
            expectation = PluginPackageExpectation(
                publisherId = PUBLISHER_ID,
                pluginId = PLUGIN_ID,
                version = PLUGIN_VERSION,
                hostApi = OfficialPluginDistributionConfiguration.CURRENT_HOST_API,
                supportedAbis = compatibleAbis,
                trustedPublisherKey = trustedKey,
            ),
        )
    }

    private suspend fun restoreManager(manager: PluginRuntimeManager, expectation: PluginPackageExpectation) {
        if (!manager.isRestorationComplete) {
            manager.restore { reference ->
                expectation.takeIf {
                    reference.pluginId == PLUGIN_ID && reference.publisherId == PUBLISHER_ID &&
                        reference.version == PLUGIN_VERSION
                }
            }
        }
    }

    private fun ElymBotApplication.pluginRuntimeManagerForQa(): PluginRuntimeManager {
        val field = javaClass.getDeclaredField("pluginRuntimeManager\$delegate")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return (field.get(this) as Lazy<PluginRuntimeManager>).value
    }

    private fun ElymBotApplication.dataRepositoryForQa(): ElymBotDataRepository {
        val graphField = javaClass.getDeclaredField("appGraph\$delegate")
        graphField.isAccessible = true
        val graph = (graphField.get(this) as? Lazy<*>)?.value
            ?: error("The existing app data repository is unavailable")
        val repositoryField = graph.javaClass.getDeclaredField("repository")
        repositoryField.isAccessible = true
        return repositoryField.get(graph) as? ElymBotDataRepository
            ?: error("The existing app data repository is unavailable")
    }

    private fun PluginRuntimeManager.installedPackageDirectoryForQa(pluginId: String): File {
        val installedField = javaClass.getDeclaredField("installed")
        installedField.isAccessible = true
        val installed = installedField.get(this) as? Map<*, *>
            ?: error("The installed package registry is unavailable")
        val record = installed[pluginId] ?: error("The installed QQ package record is unavailable")
        val directoryField = record.javaClass.getDeclaredField("packageDirectory")
        directoryField.isAccessible = true
        return directoryField.get(record) as? File ?: error("The installed package directory is unavailable")
    }

    private fun PluginRuntimeManager.packageStagerForQa(): PluginPackageStager {
        val field = javaClass.getDeclaredField("packageStager")
        field.isAccessible = true
        return field.get(this) as? PluginPackageStager ?: error("The production package verifier is unavailable")
    }

    private suspend fun publishPluginManagement(application: ElymBotApplication) {
        val field = application.javaClass.getDeclaredField("appHostManagementUiService\$delegate")
        field.isAccessible = true
        val service = (field.get(application) as Lazy<AppHostManagementUiService>).value
        service.restorePlugins()
    }

    private fun assertQqToolRegistration(manager: PluginRuntimeManager) {
        val registrations = manager.activeRegistrations()
        val toolIds = registrations.map { it.source.definition.id }.toSet()
        val toolNames = registrations.map { it.source.definition.name }.toSet()
        assertEquals(setOf("qq_official_user_info"), toolIds)
        assertEquals(toolIds, toolNames)
    }

    private suspend fun restorePlatformThroughFormalEntryOnce(
        ui: ElymBotUiService,
        manager: PluginRuntimeManager,
        identity: ToolInstallationIdentity,
    ): String {
        val runtimeState = requireNotNull(
            manager.withActivePluginHandle(
                pluginId = PLUGIN_ID,
                installationIdentity = identity,
                handleType = PlatformPluginHandle::class.java,
            ) { handle -> handle.state },
        ) { "The QQ platform handle is unavailable" }
        val currentPhase = runtimeState.value.phase
        if (currentPhase == PlatformRuntimePhase.STOPPED) {
            startPlatformThroughFormalEntry(ui)
        } else if (currentPhase == PlatformRuntimePhase.STOPPING) {
            val afterStopping = withTimeout(REPLACEMENT_RECONNECT_TIMEOUT_MS) {
                runtimeState.first { it.phase != PlatformRuntimePhase.STOPPING }.phase
            }
            if (afterStopping == PlatformRuntimePhase.STOPPED) startPlatformThroughFormalEntry(ui)
            else check(afterStopping in setOf(
                PlatformRuntimePhase.PREPARING,
                PlatformRuntimePhase.STARTING,
                PlatformRuntimePhase.CONNECTING,
                PlatformRuntimePhase.CONNECTED,
                PlatformRuntimePhase.WAITING_FOR_LOGIN,
                PlatformRuntimePhase.FAILED,
            )) { "The QQ platform did not leave its stopping state" }
        }
        val settledState = withTimeoutOrNull(REPLACEMENT_RECONNECT_TIMEOUT_MS) {
            runtimeState.first {
                it.phase in setOf(
                    PlatformRuntimePhase.CONNECTED,
                    PlatformRuntimePhase.WAITING_FOR_LOGIN,
                    PlatformRuntimePhase.FAILED,
                )
            }
        }
        if (settledState == null || settledState.phase != PlatformRuntimePhase.CONNECTED) {
            stopPlatformAfterFailedResume(ui)
            error("The saved QQ login did not reconnect without another scan")
        }
        val connectedAccountId = settledState.accountId?.takeIf(String::isNotBlank)
        if (connectedAccountId == null) {
            stopPlatformAfterFailedResume(ui)
            error("The reconnected QQ platform did not expose a verified account state")
        }
        return connectedAccountId
    }

    private suspend fun stopPlatformAfterFailedResume(ui: ElymBotUiService) {
        val mainSessionId = requireNotNull(ui.mainSession.first()) { "The isolated QA app has no main session" }.id
        check(ui.stopPlatform(mainSessionId, PLUGIN_ID) == com.elymbot.android.ui.PlatformUiActionResult.Completed) {
            "The host could not stop QQ after login recovery failed"
        }
    }

    private fun readPersistedOwnerBinding(
        context: android.content.Context,
        installationId: String,
    ): PersistedOwnerBinding? {
        val databaseFile = context.getDatabasePath("elymbot.db")
        check(databaseFile.isFile) { "The isolated QA platform database is unavailable" }
        val database = SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            return database.rawQuery(
                "SELECT accountId, actorId, conversationId FROM platform_owner_bindings WHERE pluginId = ? AND installationInstanceId = ? AND ownerBound = 1",
                arrayOf(PLUGIN_ID, installationId),
            ).use { cursor ->
                val bindings = buildList {
                    while (cursor.moveToNext()) {
                        add(
                            PersistedOwnerBinding(
                                accountId = cursor.getString(0),
                                actorId = cursor.getString(1),
                                conversationId = cursor.getString(2),
                            ),
                        )
                    }
                }
                check(bindings.size <= 1) { "The QQ installation has multiple persisted owner bindings" }
                bindings.singleOrNull()
            }
        } finally {
            database.close()
        }
    }

    private data class PersistedOwnerBinding(
        val accountId: String,
        val actorId: String,
        val conversationId: String,
    )

    private suspend fun startPlatformThroughFormalEntry(ui: ElymBotUiService) {
        val mainSessionId = requireNotNull(ui.mainSession.first()) { "The isolated QA app has no main session" }.id
        check(ui.startPlatform(mainSessionId, PLUGIN_ID) == com.elymbot.android.ui.PlatformUiActionResult.Completed) {
            "The formal host platform-start path rejected the replacement"
        }
    }

    private suspend fun awaitCompletedToolTurn(
        snapshots: ReceiveChannel<Map<String, AgentExecutionSnapshot>>,
        sessionId: String,
        previousExecutionKeys: Set<AgentExecutionKey>,
        minimumToolCalls: Int,
        timeoutMs: Long,
    ): AgentExecutionSnapshot = withTimeout(timeoutMs) {
        while (true) {
            val snapshot = snapshots.receive()[sessionId] ?: continue
            if (snapshot.executionKey !in previousExecutionKeys &&
                snapshot.phase in TERMINAL_EXECUTION_PHASES && snapshot.toolCallCount >= minimumToolCalls
            ) {
                check(snapshot.phase == AgentExecutionPhase.COMPLETED && snapshot.failureKind == null) {
                    "The synthetic-model tool turn did not complete cleanly"
                }
                return@withTimeout snapshot
            }
        }
        error("The synthetic-model tool turn did not complete")
    }

    private data class Fixture(val packageFile: File, val expectation: PluginPackageExpectation)

    private class SyntheticToolModelServer(
        private val privateMarker: String?,
        private val groupMarker: String,
        privateNonce: String,
        groupNonce: String,
        private val privateReplyText: String,
        private val groupReplyText: String,
        private val passiveReplyEnabled: Boolean,
        private val groupOnlyMode: Boolean,
    ) : Closeable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val privateComplete = CompletableDeferred<Unit>()
        private val groupComplete = CompletableDeferred<Unit>()
        private val privateToolFlowComplete = CompletableDeferred<Unit>()
        private val groupToolFlowComplete = CompletableDeferred<Unit>()
        private val failure = CompletableDeferred<Unit>()
        private val completedMarkers = mutableSetOf<String>()
        private val privateQueryCallId = "qa41-$privateNonce-private-query"
        private val privateInvalidArgumentsCallId = "qa41-$privateNonce-private-invalid-arguments"
        private val privateToolCallId = "qa41-$privateNonce-private-tool"
        private val groupQueryCallId = "qa41-$groupNonce-group-query"
        private val privateReplyCallId = "qa41-$privateNonce-passive-reply"
        private val groupReplyCallId = "qa41-$groupNonce-passive-reply"
        private val privateReplyPermit = CountDownLatch(1)
        private val groupReplyPermit = CountDownLatch(1)
        private var privateReplyIssued = false
        private var groupReplyIssued = false
        @Volatile private var groupModelInput: String? = null
        private var authorizedGroupModelInput: String? = null
        private var groupReplyAuthorized = false
        @Volatile var privateToolResultVerified: Boolean = false
            private set
        @Volatile var privateToolApiFailureClass: String? = null
            private set
        @Volatile var privateInvalidArgumentsRejected: Boolean = false
            private set
        @Volatile var privateReplyAccepted: Boolean = false
            private set
        @Volatile var groupAccountReadDenied: Boolean = false
            private set
        @Volatile var groupReplyAccepted: Boolean = false
            private set
        val port: Int get() = server.localPort
        private val worker = Thread(::serveLoop, "t04-41-synthetic-model").apply {
            isDaemon = true
            start()
        }

        suspend fun awaitPrivateCompletion() = await(privateComplete)
        suspend fun awaitGroupCompletion() = await(groupComplete)
        suspend fun awaitPrivateToolFlow() = await(privateToolFlowComplete)
        suspend fun awaitGroupToolFlow() = await(groupToolFlowComplete)

        fun authorizePrivatePassiveReply(source: VerifiedReplySource) {
            check(passiveReplyEnabled && source.target.route.scene == PlatformMessageScene.PRIVATE)
            privateReplyPermit.countDown()
        }

        fun authorizeGroupPassiveReply(source: VerifiedReplySource, expectedModelInput: String) {
            check(passiveReplyEnabled && source.target.route.scene == PlatformMessageScene.GROUP)
            check(groupModelInput == expectedModelInput) {
                "The synthetic model request did not match the exact persisted QQ group projection"
            }
            check(!groupReplyAuthorized) { "The original QQ group source already authorized a Reply" }
            authorizedGroupModelInput = expectedModelInput
            groupReplyAuthorized = true
            groupReplyPermit.countDown()
        }

        private suspend fun await(stage: CompletableDeferred<Unit>) {
            val timeout = if (stage === privateComplete || stage === privateToolFlowComplete) {
                PRIVATE_STAGE_TIMEOUT_MS
            } else {
                GROUP_STAGE_TIMEOUT_MS
            }
            withTimeout(timeout) {
                kotlinx.coroutines.selects.select<Unit> {
                    stage.onAwait { Unit }
                    failure.onAwait { error("Synthetic QQ tool-flow validation failed") }
                }
            }
        }

        private fun serveLoop() {
            try {
                while (!server.isClosed) {
                    server.accept().use(::serve)
                }
            } catch (failure: Throwable) {
                if (!server.isClosed) this.failure.completeExceptionally(IllegalStateException("Synthetic model server failed"))
            }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input)
            check(requestLine.startsWith("POST /v1/chat/completions ")) { "Unexpected synthetic model endpoint" }
            var contentLength: Int? = null
            while (true) {
                val header = readLine(input)
                if (header.isEmpty()) break
                val separator = header.indexOf(':')
                if (separator > 0 && header.substring(0, separator).equals("Content-Length", ignoreCase = true)) {
                    contentLength = header.substring(separator + 1).trim().toIntOrNull()
                }
            }
            val length = contentLength ?: error("Synthetic model request omitted Content-Length")
            check(length in 1..MAX_REQUEST_BYTES) { "Synthetic model request exceeded the QA limit" }
            val bytes = ByteArray(length)
            DataInputStream(input).readFully(bytes)
            val request = JSONObject(String(bytes, StandardCharsets.UTF_8))
            val response = try {
                responseFor(request)
            } catch (_: Throwable) {
                failure.completeExceptionally(IllegalStateException("Synthetic fixture validation failed"))
                errorResponse()
            }
            val encoded = response.toByteArray(StandardCharsets.UTF_8)
            val output = BufferedOutputStream(socket.getOutputStream())
            val status = if (failure.isCompleted) "500 Internal Server Error" else "200 OK"
            output.write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${encoded.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            output.write(encoded)
            output.flush()
        }

        private fun responseFor(request: JSONObject): String {
            val marker = currentMarker(request) ?: return finalResponse()
            if (privateMarker != null && marker == privateMarker) return privateResponse(request)
            return if (marker == groupMarker && (groupOnlyMode || privateComplete.isCompleted)) {
                groupResponse(request)
            } else {
                finalResponse()
            }
        }

        private fun privateResponse(request: JSONObject): String {
            val marker = privateMarker ?: return finalResponse()
            if (marker in completedMarkers) return finalResponse()
            toolResultOrNull(request, privateReplyCallId)?.let { content ->
                check(privateReplyIssued) { "The private passive reply result had no matching call" }
                checkReplyAccepted(content)
                privateReplyAccepted = true
                completedMarkers += marker
                privateComplete.complete(Unit)
                return finalResponse()
            }
            check(!privateReplyIssued) { "The private passive reply call was not returned exactly once" }
            toolResultOrNull(request, privateToolCallId)?.let { content ->
                privateToolApiFailureClass = checkApiResult(
                    content,
                    mapOf(
                        "username" to { value: Any -> value is String && value.isNotBlank() },
                        "allow_proactive_msg" to { value: Any -> value is Boolean },
                    ),
                )
                privateToolResultVerified = privateToolApiFailureClass == null
                privateToolFlowComplete.complete(Unit)
                if (passiveReplyEnabled && privateToolResultVerified) {
                    awaitReplyPermit(privateReplyPermit)
                    privateReplyIssued = true
                    return replyToolCall(privateReplyCallId, privateReplyText)
                }
                completedMarkers += marker
                privateComplete.complete(Unit)
                return finalResponse()
            }
            toolResultOrNull(request, privateInvalidArgumentsCallId)?.let { content ->
                check(content == "arguments contains an unsupported field.") {
                    "The private user-info tool did not reject the synthetic unsupported argument"
                }
                privateInvalidArgumentsRejected = true
                return toolCall(privateToolCallId, "qq_official_user_info")
            }
            toolResultOrNull(request, privateQueryCallId)?.let { content ->
                checkQueryResult(content, "qq_official_user_info", setOf("available"))
                return toolCall(
                    privateInvalidArgumentsCallId,
                    "qq_official_user_info",
                    JSONObject().put("probe", "unsupported-synthetic-argument").toString(),
                )
            }
            return toolQuery(privateQueryCallId, "qq_official_user_info")
        }

        private fun groupResponse(request: JSONObject): String {
            if (groupMarker in completedMarkers) return finalResponse()
            toolResultOrNull(request, groupReplyCallId)?.let { content ->
                check(groupReplyIssued) { "The group passive reply result had no matching call" }
                checkReplyAccepted(content)
                groupReplyAccepted = true
                completedMarkers += groupMarker
                groupComplete.complete(Unit)
                return finalResponse()
            }
            check(!groupReplyIssued) { "The group passive reply call was not returned exactly once" }
            toolResultOrNull(request, groupQueryCallId)?.let { content ->
                checkQueryResult(content, "qq_official_user_info", setOf("source_denied"))
                groupAccountReadDenied = true
                groupToolFlowComplete.complete(Unit)
                if (passiveReplyEnabled) {
                    awaitReplyPermit(groupReplyPermit)
                    check(groupReplyAuthorized && groupModelInput == authorizedGroupModelInput) {
                        "The QQ group Reply permit did not match the verified model input"
                    }
                    groupReplyIssued = true
                    return replyToolCall(groupReplyCallId, groupReplyText)
                } else {
                    completedMarkers += groupMarker
                    groupComplete.complete(Unit)
                    return finalResponse()
                }
            }
            return toolQuery(groupQueryCallId, "qq_official_user_info")
        }

        private fun currentMarker(request: JSONObject): String? {
            val text = lastUserText(request) ?: return null
            privateMarker?.takeIf { text == it }?.let { return it }
            val groupInput = groupMarkerProjection(text, groupMarker) ?: return null
            groupModelInput = groupInput
            return groupMarker
        }

        private fun lastUserText(request: JSONObject): String? {
            val messages = request.optJSONArray("messages") ?: return null
            for (index in messages.length() - 1 downTo 0) {
                val message = messages.getJSONObject(index)
                if (message.optString("role") != "user") continue
                return when (val content = message.opt("content")) {
                    is String -> content
                    is JSONArray -> buildString {
                        for (partIndex in 0 until content.length()) {
                            append(content.optJSONObject(partIndex)?.takeIf { it.optString("type") == "text" }
                                ?.optString("text").orEmpty())
                        }
                    }
                    else -> ""
                }
            }
            return null
        }

        private fun groupMarkerProjection(text: String, marker: String): String? {
            val normalized = text.trim()
            if (normalized.isEmpty() || !normalized.endsWith(marker) ||
                Regex(Regex.escape(marker)).findAll(normalized).count() != 1
            ) return null
            val prefix = normalized.removeSuffix(marker)
            val mention = prefix.trimEnd()
            if (prefix.removePrefix(mention).any { !it.isWhitespace() }) return null
            val isSelfMention = mention == SELF_MENTION_FALLBACK ||
                (mention.startsWith("@") && mention.length <= 129 && mention.drop(1).isNotBlank() &&
                    mention.none { it.isISOControl() })
            return normalized.takeIf { isSelfMention }
        }

        private fun checkQueryResult(
            content: String,
            expectedTool: String,
            acceptedStatuses: Set<String>,
        ): String {
            val result = JSONObject(content)
            val tools = result.optJSONArray("tools") ?: error("ToolQuery returned no tool list")
            check(tools.length() == 1) { "ToolQuery returned an unexpected result count" }
            val tool = tools.getJSONObject(0)
            val status = tool.optString("status")
            check(tool.optString("toolName") == expectedTool && status in acceptedStatuses) {
                "ToolQuery did not match the expected authorized source"
            }
            return status
        }

        private fun checkApiResult(
            content: String,
            allowedFields: Map<String, (Any) -> Boolean>,
        ): String? {
            if (!content.trimStart().startsWith("{")) return "non_json"
            val tokener = JSONTokener(content)
            val parsed = try {
                tokener.nextValue()
            } catch (_: Exception) {
                return "non_json"
            }
            if (tokener.nextClean() != '\u0000') return "non_json"
            val result = parsed as? JSONObject ?: return "invalid_response"
            val presentFields = allowedFields.mapNotNull { (key, validator) ->
                if (!result.has(key) || result.isNull(key)) {
                    null
                } else {
                    val value = result.opt(key) ?: return@mapNotNull null
                    key to (value to validator)
                }
            }
            val hasExpectedField = presentFields.any { (_, pair) -> pair.second(pair.first) }
            val hasInvalidAllowedField = presentFields.any { (_, pair) -> !pair.second(pair.first) }
            val apiFailureStatus = when {
                !result.has("status") || result.isNull("status") -> null
                result.opt("status") is String -> result.optString("status").takeIf(String::isNotBlank)
                else -> return "invalid_response"
            }
            if (hasExpectedField && !hasInvalidAllowedField && apiFailureStatus == null) return null
            if (presentFields.isNotEmpty() || apiFailureStatus.isNullOrBlank()) return "invalid_response"
            return if (apiFailureStatus in API_FAILURE_CLASSIFICATIONS) {
                apiFailureStatus
            } else {
                "unsupported"
            }
        }

        private fun toolResultOrNull(request: JSONObject, callId: String): String? {
            val messages = request.optJSONArray("messages") ?: error("Synthetic model request omitted messages")
            for (index in messages.length() - 1 downTo 0) {
                val message = messages.getJSONObject(index)
                if (message.optString("role") == "tool" && message.optString("tool_call_id") == callId) {
                    return message.optString("content")
                }
            }
            return null
        }

        private fun toolQuery(callId: String, toolName: String) = toolResponse(
            ModelToolCall(callId, "ToolQuery", JSONObject().put("toolName", toolName).toString()),
        )

        private fun toolCall(callId: String, toolName: String, argumentsJson: String = "{}") = toolResponse(
            ModelToolCall(callId, toolName, argumentsJson),
        )

        private fun replyToolCall(callId: String, text: String) = toolResponse(
            ModelToolCall(
                callId,
                "reply",
                JSONObject().put("messages", JSONArray().put(JSONObject().put("text", text))).toString(),
            ),
        )

        private fun checkReplyAccepted(content: String) {
            check(content == "Reply accepted for durable delivery (1 message).") {
                "The host Reply tool did not accept exactly one synthetic reply"
            }
        }

        private fun awaitReplyPermit(permit: CountDownLatch) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REPLY_SOURCE_TIMEOUT_MS)
            while (!server.isClosed && System.nanoTime() < deadline) {
                if (permit.await(REPLY_GATE_POLL_MS, TimeUnit.MILLISECONDS)) return
            }
            error("The synthetic model did not receive a verified source authorization for the passive reply")
        }

        private fun toolResponse(call: ModelToolCall): String = JSONObject()
            .put("id", "qa41-${call.callId}")
            .put("object", "chat.completion")
            .put("created", 0)
            .put("model", MODEL_ID)
            .put("choices", JSONArray().put(
                JSONObject()
                    .put("index", 0)
                    .put("message", JSONObject()
                        .put("role", "assistant")
                        .put("content", JSONObject.NULL)
                        .put("tool_calls", JSONArray().put(
                            JSONObject()
                                .put("id", call.callId)
                                .put("type", "function")
                                .put("function", JSONObject()
                                    .put("name", call.name)
                                    .put("arguments", call.argumentsJson),
                                ),
                        )),
                    )
                    .put("finish_reason", "tool_calls"),
            )).toString()

        private fun finalResponse() = JSONObject()
            .put("id", "qa41-final")
            .put("object", "chat.completion")
            .put("created", 0)
            .put("model", MODEL_ID)
            .put("choices", JSONArray().put(
                JSONObject()
                    .put("index", 0)
                    .put("message", JSONObject().put("role", "assistant").put("content", ""))
                    .put("finish_reason", "stop"),
            )).toString()

        private fun errorResponse() = JSONObject()
            .put("error", JSONObject().put("message", "Synthetic QA fixture failure"))
            .toString()

        private fun readLine(input: BufferedInputStream): String {
            val bytes = ArrayList<Byte>()
            while (true) {
                val next = input.read()
                if (next < 0) error("Unexpected end of synthetic model request")
                if (next == '\n'.code) break
                if (next != '\r'.code) bytes += next.toByte()
                check(bytes.size <= MAX_HEADER_LINE_BYTES) { "Synthetic model request header was too large" }
            }
            return String(bytes.toByteArray(), StandardCharsets.US_ASCII)
        }

        override fun close() {
            server.close()
            worker.join(1000)
        }
    }

    private class SyntheticMediaReplyModelServer(
        private val currentMarker: String?,
        private val referenceMarker: String?,
        private val historyMarker: String?,
        private val replyText: String,
        private val expectedMediaName: String?,
        private val expectedMediaSha256: String,
    ) : Closeable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        private val completed = CompletableDeferred<Unit>()
        private val validatedMediaSource = CompletableDeferred<String>()
        private val failure = CompletableDeferred<Unit>()
        private val mediaReplyPermit = CountDownLatch(1)
        private val mediaReplyAuthorized = AtomicBoolean(false)
        private val mediaReplyCallId = "qa41-media-${UUID.randomUUID()}"
        private var mediaReplyIssued = false
        @Volatile private var validatedMarker: String? = null
        @Volatile private var authorizedMarker: String? = null
        @Volatile var mediaReplyAccepted: Boolean = false
            private set
        val port: Int get() = server.localPort
        private val worker = Thread(::serveLoop, "t04-41-synthetic-media-model").apply {
            isDaemon = true
            start()
        }

        suspend fun awaitMediaReply() {
            kotlinx.coroutines.withTimeout(PRIVATE_STAGE_TIMEOUT_MS) {
                kotlinx.coroutines.selects.select<Unit> {
                    completed.onAwait { Unit }
                    failure.onAwait { error("Synthetic media reply validation failed") }
                }
            }
        }

        suspend fun awaitValidatedMediaSource(): String = kotlinx.coroutines.withTimeout(PRIVATE_STAGE_TIMEOUT_MS) {
            kotlinx.coroutines.selects.select {
                validatedMediaSource.onAwait { it }
                failure.onAwait { error("Synthetic media source validation failed") }
            }
        }

        fun authorizeMediaReply(marker: String) {
            check(validatedMarker == marker && validatedMediaSource.isCompleted) {
                "The media source was not validated by this synthetic request"
            }
            check(mediaReplyAuthorized.compareAndSet(false, true)) {
                "The original private media source already authorized a Reply"
            }
            authorizedMarker = marker
            mediaReplyPermit.countDown()
        }

        private fun serveLoop() {
            try {
                while (!server.isClosed) server.accept().use(::serve)
            } catch (_: Throwable) {
                if (!server.isClosed) failure.completeExceptionally(IllegalStateException("Synthetic model server failed"))
            }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input)
            check(requestLine.startsWith("POST /v1/chat/completions ")) { "Unexpected synthetic model endpoint" }
            var contentLength: Int? = null
            while (true) {
                val header = readLine(input)
                if (header.isEmpty()) break
                val separator = header.indexOf(':')
                if (separator > 0 && header.substring(0, separator).equals("Content-Length", ignoreCase = true)) {
                    contentLength = header.substring(separator + 1).trim().toIntOrNull()
                }
            }
            val length = contentLength ?: error("Synthetic model request omitted Content-Length")
            check(length in 1..MAX_REQUEST_BYTES) { "Synthetic model request exceeded the QA limit" }
            val bytes = ByteArray(length)
            DataInputStream(input).readFully(bytes)
            val request = JSONObject(String(bytes, StandardCharsets.UTF_8))
            val response = try {
                responseFor(request)
            } catch (_: Throwable) {
                failure.completeExceptionally(IllegalStateException("Synthetic media fixture validation failed"))
                errorResponse()
            }
            val encoded = response.toByteArray(StandardCharsets.UTF_8)
            val output = BufferedOutputStream(socket.getOutputStream())
            val status = if (failure.isCompleted) "500 Internal Server Error" else "200 OK"
            output.write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${encoded.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            output.write(encoded)
            output.flush()
        }

        private fun responseFor(request: JSONObject): String {
            if (hasTool(request, "capability_probe")) {
                return toolResponse(ModelToolCall(
                    callId = "qa41-capability-probe",
                    name = "capability_probe",
                    argumentsJson = """{"probe":"elymbot"}""",
                ))
            }
            val lastUserText = lastUserTextParts(request).joinToString("\n")
            if ("Name the four block colors in order:" in lastUserText) {
                return finalResponse("red blue green yellow")
            }
            if ("Reply with OK." in lastUserText) return finalResponse("OK")
            val textParts = lastUserTextParts(request)
            val marker = listOfNotNull(currentMarker, referenceMarker, historyMarker)
                .filter { expected -> textParts.count { it == expected } == 1 }
                .singleOrNull() ?: return finalResponse()

            toolResultOrNull(request, mediaReplyCallId)?.let { content ->
                check(mediaReplyIssued && authorizedMarker == marker &&
                    content == "Reply accepted for durable delivery."
                ) {
                    "The host did not durably accept exactly one media Reply"
                }
                mediaReplyAccepted = true
                completed.complete(Unit)
                return finalResponse()
            }
            check(!mediaReplyIssued) { "The media Reply call was repeated without a result" }
            val expectedSource = when (marker) {
                currentMarker -> ReplyMediaSource.CURRENT.name
                referenceMarker -> ReplyMediaSource.REFERENCE.name
                historyMarker -> ReplyMediaSource.HISTORY.name
                else -> error("The media source marker is outside this synthetic stage")
            }
            if (expectedSource == ReplyMediaSource.HISTORY.name) {
                check(lastUserImageUrlCount(request) == 0) {
                    "The history-image command unexpectedly included a current image"
                }
            } else {
                check(lastUserImageSha256(request) == expectedMediaSha256) {
                    "The current or explicitly referenced image did not match the generated QA sample"
                }
            }
            val offered = offeredReplyMedia(request)
            check(offered.size == 1) { "The current turn did not offer exactly one media token" }
            val option = offered.single()
            check(option.optString("kind") == ReplyMediaKind.IMAGE.name &&
                option.optString("source") == expectedSource &&
                (expectedSource == ReplyMediaSource.HISTORY.name ||
                    (expectedSource != ReplyMediaSource.REFERENCE.name || option.optString("name") == expectedMediaName) &&
                    (option.optString("name").isBlank() || option.optString("name") == expectedMediaName))
            ) { "The only offered media token was not the unique current, quoted, or verified history QA image" }
            val token = option.optString("token")
            check(token.isNotBlank()) { "The host did not issue a media token" }
            check(validatedMarker == null) { "The current media request was not unique" }
            validatedMarker = marker
            check(validatedMediaSource.complete(marker)) { "The current media request was not unique" }
            check(mediaReplyPermit.await(REPLY_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                "The original private media source did not authorize Reply in time"
            }
            check(authorizedMarker == marker) { "The Reply gate was not authorized for this media source" }
            mediaReplyIssued = true
            return mediaReplyToolCall(mediaReplyCallId, replyText, token)
        }

        private fun hasTool(request: JSONObject, expectedName: String): Boolean {
            val tools = request.optJSONArray("tools") ?: return false
            return (0 until tools.length()).any { index ->
                tools.optJSONObject(index)?.optJSONObject("function")?.optString("name") == expectedName
            }
        }

        private fun lastUserTextParts(request: JSONObject): List<String> {
            val messages = request.optJSONArray("messages") ?: error("Synthetic model request omitted messages")
            for (index in messages.length() - 1 downTo 0) {
                val message = messages.getJSONObject(index)
                if (message.optString("role") != "user") continue
                return when (val content = message.opt("content")) {
                    is String -> listOf(content)
                    is JSONArray -> (0 until content.length()).mapNotNull { partIndex ->
                        content.optJSONObject(partIndex)?.takeIf { it.optString("type") == "text" }
                            ?.optString("text")
                    }
                    else -> emptyList()
                }
            }
            return emptyList()
        }

        private fun lastUserImageSha256(request: JSONObject): String? {
            val messages = request.optJSONArray("messages") ?: return null
            val userMessage = (messages.length() - 1 downTo 0).firstNotNullOfOrNull { index ->
                messages.getJSONObject(index).takeIf { it.optString("role") == "user" }
            } ?: return null
            val content = userMessage.optJSONArray("content") ?: return null
            val imageParts = (0 until content.length()).mapNotNull { index ->
                content.optJSONObject(index)?.takeIf { it.optString("type") == "image_url" }
                    ?.optJSONObject("image_url")?.optString("url")
            }
            if (imageParts.size != 1) return null
            val dataUrl = imageParts.single()
            if (!dataUrl.startsWith("data:image/")) return null
            val encodedBytes = dataUrl.substringAfter(";base64,", missingDelimiterValue = "")
            if (encodedBytes.isEmpty()) return null
            val decoded = runCatching { java.util.Base64.getDecoder().decode(encodedBytes) }.getOrNull() ?: return null
            return MessageDigest.getInstance("SHA-256").digest(decoded)
                .joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        }

        private fun lastUserImageUrlCount(request: JSONObject): Int? {
            val messages = request.optJSONArray("messages") ?: return null
            val userMessage = (messages.length() - 1 downTo 0).firstNotNullOfOrNull { index ->
                messages.getJSONObject(index).takeIf { it.optString("role") == "user" }
            } ?: return null
            return when (val content = userMessage.opt("content")) {
                is String -> 0
                is JSONArray -> (0 until content.length()).count { index ->
                    content.optJSONObject(index)?.optString("type") == "image_url"
                }
                else -> null
            }
        }

        private fun offeredReplyMedia(request: JSONObject): List<JSONObject> {
            val tools = request.optJSONArray("tools") ?: return emptyList()
            val replyTool = (0 until tools.length()).mapNotNull { index ->
                tools.optJSONObject(index)?.optJSONObject("function")
                    ?.takeIf { it.optString("name") == "reply" }
            }.singleOrNull() ?: return emptyList()
            val description = replyTool.optString("description")
            val mediaJson = description.substringAfter("Available media: ", missingDelimiterValue = "")
            if (mediaJson.isBlank()) return emptyList()
            val parsed = runCatching { JSONTokener(mediaJson).nextValue() }.getOrNull() as? JSONArray
                ?: return emptyList()
            return (0 until parsed.length()).mapNotNull { parsed.optJSONObject(it) }
        }

        private fun toolResultOrNull(request: JSONObject, callId: String): String? {
            val messages = request.optJSONArray("messages") ?: return null
            for (index in messages.length() - 1 downTo 0) {
                val message = messages.getJSONObject(index)
                if (message.optString("role") == "tool" && message.optString("tool_call_id") == callId) {
                    return message.optString("content")
                }
            }
            return null
        }

        private fun mediaReplyToolCall(callId: String, text: String, token: String) = toolResponse(
            ModelToolCall(
                callId = callId,
                name = "reply",
                argumentsJson = JSONObject().put(
                    "messages",
                    JSONArray().put(JSONObject().put(
                        "segments",
                        JSONArray()
                            .put(JSONObject().put("text", text))
                            .put(JSONObject().put("token", token)),
                    )),
                ).toString(),
            ),
        )

        private fun toolResponse(call: ModelToolCall) = JSONObject()
            .put("id", "qa41-${call.callId}")
            .put("object", "chat.completion")
            .put("created", 0)
            .put("model", MODEL_ID)
            .put("choices", JSONArray().put(
                JSONObject()
                    .put("index", 0)
                    .put("message", JSONObject()
                        .put("role", "assistant")
                        .put("content", JSONObject.NULL)
                        .put("tool_calls", JSONArray().put(
                            JSONObject()
                                .put("id", call.callId)
                                .put("type", "function")
                                .put("function", JSONObject()
                                    .put("name", call.name)
                                    .put("arguments", call.argumentsJson),
                                ),
                        )),
                    )
                    .put("finish_reason", "tool_calls"),
            )).toString()

        private fun finalResponse(text: String = "") = JSONObject()
            .put("id", "qa41-media-final")
            .put("object", "chat.completion")
            .put("created", 0)
            .put("model", MODEL_ID)
            .put("choices", JSONArray().put(
                JSONObject()
                    .put("index", 0)
                    .put("message", JSONObject().put("role", "assistant").put("content", text))
                    .put("finish_reason", "stop"),
            )).toString()

        private fun errorResponse() = JSONObject()
            .put("error", JSONObject().put("message", "Synthetic media fixture failure"))
            .toString()

        private fun readLine(input: BufferedInputStream): String {
            val bytes = ArrayList<Byte>()
            while (true) {
                val next = input.read()
                if (next < 0) error("Unexpected end of synthetic media request")
                if (next == '\n'.code) break
                if (next != '\r'.code) bytes += next.toByte()
                check(bytes.size <= MAX_HEADER_LINE_BYTES) { "Synthetic media request header was too large" }
            }
            return String(bytes.toByteArray(), StandardCharsets.US_ASCII)
        }

        override fun close() {
            mediaReplyPermit.countDown()
            server.close()
            worker.join(1000)
        }
    }

    private companion object {
        const val TAG = "T04.41-QA"
        const val QA_STAGE_ARGUMENT = "t04QqOfficialQa"
        const val ISOLATED_APPLICATION_ID = "com.elymbot.android.alpha.debug.qa41"
        const val FIXTURE_DIRECTORY = "t04-41-qq-official-qa"
        const val MEDIA_SAMPLE_DIRECTORY = "t04-41-qq-media-qa"
        const val PRIVATE_MARKER_PREFIX = "T04.41.QA.PRIVATE."
        const val GROUP_MARKER_PREFIX = "T04.41.QA.GROUP."
        const val SELF_MENTION_FALLBACK = "[The bot was mentioned]"
        const val MEDIA_MARKER_PREFIX = "T04.41.QA.MEDIA."
        const val PRIVATE_NONCE_ARGUMENT = "t04QqPrivateNonce"
        const val GROUP_NONCE_ARGUMENT = "t04QqGroupNonce"
        const val MEDIA_NONCE_ARGUMENT = "t04QqMediaNonce"
        const val HISTORY_MEDIA_COMMAND_NONCE_ARGUMENT = "t04QqHistoryCommandNonce"
        const val HISTORY_IMAGE_MAX_BYTES = 32L * 1024 * 1024
        const val PASSIVE_REPLY_ARGUMENT = "t04QqPassiveReply"
        const val PASSIVE_REPLY_MODE = "once-per-source"
        const val REPLACE_VERSION_ARGUMENT = "t04QqReplaceExpectedVersion"
        const val REPLACE_PACKAGE_SHA256_ARGUMENT = "t04QqReplacePackageSha256"
        val PACKAGE_SHA256_PATTERN = Regex("[A-Fa-f0-9]{64}")
        const val PRIVATE_REPLY_PREFIX = "T04.41 QA private "
        const val GROUP_REPLY_PREFIX = "T04.41 QA group "
        const val MEDIA_REPLY_PREFIX = "T04.41 QA media "
        val MARKER_NONCE_PATTERN = Regex("[A-Za-z0-9]{12,32}")
        const val PLUGIN_ID = "qq-official"
        const val PUBLISHER_ID = "elymbot"
        const val PLUGIN_VERSION = "0.4.0-alpha.4.local.1-debug"
        const val TRUSTED_PUBLISHER_DER_SHA256 = "20741F6C2963E3EC2ECB51586E969F5996160E2736514A6DE6045CA8D642ACCC"
        const val MODEL_ID = "qa41-synthetic"
        val API_FAILURE_CLASSIFICATIONS = setOf(
            "invalid_arguments",
            "account_changed",
            "not_authorized",
            "not_connected",
            "invalid_target",
            "permission_denied",
            "rate_limited",
            "query_failed",
            "invalid_response",
            "unsupported",
            "non_json",
        )
        const val MAX_PACKAGE_BYTES = 64L * 1024 * 1024
        const val MAX_PUBLIC_KEY_BYTES = 8192L
        const val MAX_REQUEST_BYTES = 1024 * 1024
        const val MAX_HEADER_LINE_BYTES = 8192
        const val SOCKET_TIMEOUT_MS = 30_000
        const val PRIVATE_STAGE_TIMEOUT_MS = 30 * 60 * 1000L
        const val GROUP_STAGE_TIMEOUT_MS = 20 * 60 * 1000L
        const val LIFECYCLE_STAGE_TIMEOUT_MS = 5 * 60 * 1000L
        const val PLUGIN_UI_SYNC_TIMEOUT_MS = 30_000L
        const val LOCAL_MODEL_PROBE_TIMEOUT_MS = 120_000L
        const val REPLACEMENT_RECONNECT_TIMEOUT_MS = 2 * 60 * 1000L
        const val REPLY_SOURCE_TIMEOUT_MS = 120_000L
        const val REPLY_TARGET_POLL_MS = 250L
        const val REPLY_DELIVERY_TIMEOUT_MS = 5 * 60 * 1000L
        const val REPLY_GATE_POLL_MS = 100L
        val TERMINAL_EXECUTION_PHASES = setOf(
            AgentExecutionPhase.COMPLETED,
            AgentExecutionPhase.FAILED,
            AgentExecutionPhase.INTERRUPTED,
            AgentExecutionPhase.TIMED_OUT,
        )
    }
}

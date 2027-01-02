package com.elymbot.android.ui

import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.android.session.PlatformAccountSettings
import com.elymbot.android.session.PlatformAdmissionRules
import com.elymbot.android.session.PlatformGroupRules
import com.elymbot.android.session.PlatformGroupTrigger
import com.elymbot.android.session.PlatformHostingMode
import com.elymbot.android.session.PlatformHostingSettings
import com.elymbot.android.session.PlatformPrivateMode
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import com.elymbot.core.contract.PlatformLoginChallenge
import com.elymbot.core.contract.PlatformQrMatrix
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrBotSettingsUiTest {
    private fun baseSettings(
        privateUsers: Set<String> = emptySet(),
        groupRules: Map<String, PlatformGroupRules> = emptyMap(),
    ): PlatformAccountSettings = PlatformAccountSettings(
        type = PlatformAccountType.BOT,
        rules = PlatformAdmissionRules(
            privateMode = PlatformPrivateMode.ALLOWLIST,
            privateUsers = privateUsers,
            groupRules = groupRules,
        ),
        hosting = PlatformHostingSettings(mode = PlatformHostingMode.ALWAYS, autoReplyEnabled = true),
    )

    private fun sampleChallenge(): PlatformLoginChallenge = PlatformLoginChallenge(
        qrMatrix = PlatformQrMatrix.copyOf(1, listOf(true)),
        expiresAtEpochMillis = Long.MAX_VALUE,
    )

    @Test
    fun previousLoginOnlyChangesTheStoppedOfficialBotEntryWithoutAnAccount() {
        assertTrue(showQrBotStartWithoutAccount(QrBotPluginId, PlatformRuntimePhase.STOPPED, true))
        assertFalse(showQrBotStartWithoutAccount(QrBotPluginId, PlatformRuntimePhase.STOPPED, false))
        assertFalse(showQrBotStartWithoutAccount(QrBotPluginId, PlatformRuntimePhase.WAITING_FOR_LOGIN, true))
        assertFalse(showQrBotStartWithoutAccount(QrBotPluginId, PlatformRuntimePhase.FAILED, true))
        assertFalse(showQrBotStartWithoutAccount("other", PlatformRuntimePhase.STOPPED, true))
    }

    @Test
    fun loginSheetPhaseNeverInfersScannedAndDistinguishesConnectingAndRefetchStates() {
        assertEquals(
            QrBotLoginSheetPhase.WaitingForChallenge,
            resolveQrBotLoginSheetPhase(
                runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, loginChallenge = null),
                verificationRequired = false,
                challengeExpired = false,
            ),
        )
        assertEquals(
            QrBotLoginSheetPhase.Connecting,
            resolveQrBotLoginSheetPhase(
                runtime = PlatformRuntimeState(PlatformRuntimePhase.CONNECTING, loginChallenge = null),
                verificationRequired = false,
                challengeExpired = false,
            ),
        )
        assertEquals(
            QrBotLoginSheetPhase.QrReady,
            resolveQrBotLoginSheetPhase(
                runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, loginChallenge = sampleChallenge()),
                verificationRequired = false,
                challengeExpired = false,
            ),
        )
        assertEquals(
            QrBotLoginSheetPhase.QrExpired,
            resolveQrBotLoginSheetPhase(
                runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, loginChallenge = sampleChallenge()),
                verificationRequired = false,
                challengeExpired = true,
            ),
        )
        assertEquals(
            QrBotLoginSheetPhase.StoppedOrFailed,
            resolveQrBotLoginSheetPhase(
                runtime = PlatformRuntimeState(PlatformRuntimePhase.FAILED, loginChallenge = null),
                verificationRequired = false,
                challengeExpired = false,
            ),
        )
        assertEquals(
            QrBotLoginSheetPhase.VerificationCode,
            resolveQrBotLoginSheetPhase(
                runtime = PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN, loginChallenge = null),
                verificationRequired = true,
                challengeExpired = false,
            ),
        )
    }

    @Test
    fun rapidPrivateAllowlistTogglesComposeAtomicallyWithoutDroppingSelections() = runBlocking {
        val queue = QrBotSettingsMutationQueue()
        val observed = PlatformAccountPolicySnapshot(revision = 1L, settings = baseSettings())

        assertTrue(queue.enqueue(observed) { it.togglePrivateAllowlistUser("u1") })
        assertFalse(queue.enqueue(observed) { it.togglePrivateAllowlistUser("u2") })
        assertFalse(queue.enqueue(observed) { it.togglePrivateAllowlistUser("u3") })
        assertFalse(queue.enqueue(observed) { it.togglePrivateAllowlistUser("u2") })

        assertEquals(setOf("u1", "u3"), queue.currentSettings(observed)?.rules?.privateUsers)

        val savedSnapshots = mutableListOf<Pair<Long, Set<String>>>()
        val result = queue.drain(
            observed = observed,
            save = { expectedRev, target ->
                savedSnapshots += expectedRev to target.rules.privateUsers
                if (expectedRev == 1L) {
                    // Simulate another rapid toggle arriving mid-flight before the first write completes.
                    assertFalse(queue.enqueue(observed) { it.togglePrivateAllowlistUser("u4") })
                }
                PlatformUiActionResult.Completed
            },
        )

        assertEquals(PlatformUiActionResult.Completed, result)
        assertEquals(
            listOf(1L to setOf("u1", "u3"), 2L to setOf("u1", "u3", "u4")),
            savedSnapshots,
        )
        assertEquals(setOf("u1", "u3", "u4"), queue.currentSettings(observed)?.rules?.privateUsers)
        assertEquals(3L, queue.effectivePolicy(observed)?.revision)
        assertFalse(queue.inFlight)
    }

    @Test
    fun rapidGroupMemberAllowlistTogglesComposeAtomicallyAndPreserveMentionTrigger() = runBlocking {
        val queue = QrBotSettingsMutationQueue()
        val initialGroup = PlatformGroupRules(
            enabled = true,
            memberIds = emptySet(),
            topicIds = null,
            triggers = setOf(PlatformGroupTrigger.MENTION),
        )
        val observed = PlatformAccountPolicySnapshot(
            revision = 4L,
            settings = baseSettings(groupRules = mapOf("g1" to initialGroup)),
        )

        assertTrue(queue.enqueue(observed) { it.toggleGroupMemberAllowlistUser("g1", "m1") })
        assertFalse(queue.enqueue(observed) { it.toggleGroupMemberAllowlistUser("g1", "m2") })
        assertFalse(queue.enqueue(observed) { it.toggleGroupMemberAllowlistUser("g1", "m1") })

        val result = queue.drain(
            observed = observed,
            save = { _, _ -> PlatformUiActionResult.Completed },
        )

        assertEquals(PlatformUiActionResult.Completed, result)
        val savedGroup = queue.currentSettings(observed)?.rules?.groupRules?.get("g1")
        assertEquals(setOf("m2"), savedGroup?.memberIds)
        assertEquals(setOf(PlatformGroupTrigger.MENTION), savedGroup?.triggers)
        assertNull(savedGroup?.topicIds)
    }

    @Test
    fun saveFailureRollsBackUnsavedOptimisticSelections() = runBlocking {
        val queue = QrBotSettingsMutationQueue()
        val observed = PlatformAccountPolicySnapshot(
            revision = 2L,
            settings = baseSettings(privateUsers = setOf("u1")),
        )

        assertTrue(queue.enqueue(observed) { it.togglePrivateAllowlistUser("u2") })
        assertFalse(queue.enqueue(observed) { it.togglePrivateAllowlistUser("u3") })
        assertEquals(setOf("u1", "u2", "u3"), queue.currentSettings(observed)?.rules?.privateUsers)

        val result = queue.drain(
            observed = observed,
            save = { _, _ -> PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict) },
        )

        assertEquals(PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict), result)
        assertEquals(setOf("u1"), queue.currentSettings(observed)?.rules?.privateUsers)
        assertNull(queue.pending)
        assertFalse(queue.inFlight)
    }

    @Test
    fun pickerBuildsAbsentSelectionsAndFiltersByNicknameOrGroupCard() {
        val directory = listOf(
            PlatformDirectoryEntry(id = "m1", kind = PlatformDirectoryKind.USER, title = "群名片甲", parentId = "g1", username = "原昵称乙"),
            PlatformDirectoryEntry(id = "m2", kind = PlatformDirectoryKind.USER, title = "同名丙", parentId = "g1", username = "同名丙"),
        )
        val candidates = buildQrBotPickerCandidates(directory, selectedIds = setOf("m1", "absent_id"))

        assertEquals(listOf("m1", "m2", "absent_id"), candidates.map { it.id })
        assertEquals("原昵称乙", candidates[0].secondaryName)
        assertNull(candidates[1].secondaryName)
        assertTrue(candidates[2].absent)

        assertEquals(
            listOf("m1"),
            filterQrBotPickerCandidates(candidates, setOf("m1", "absent_id"), onlySelected = false, query = "原昵称").map { it.id },
        )
        assertEquals(
            listOf("m1"),
            filterQrBotPickerCandidates(candidates, setOf("m1", "absent_id"), onlySelected = true, query = "群名片").map { it.id },
        )
        assertEquals(
            listOf("m1", "absent_id"),
            filterQrBotPickerCandidates(candidates, setOf("m1", "absent_id"), onlySelected = true, query = "").map { it.id },
        )
    }

    @Test
    fun newAndSavedGroupRulesEnforceMentionOnlyAndValidAdmissionDefaults() {
        val unconfigured = PlatformAccountSettings(
            type = PlatformAccountType.BOT,
            rules = PlatformAdmissionRules(
                privateMode = null,
                groupRules = mapOf(
                    "g_legacy" to PlatformGroupRules(
                        enabled = true,
                        memberIds = setOf("m1"),
                        topicIds = setOf("t1"),
                        triggers = setOf(
                            PlatformGroupTrigger.MENTION,
                            PlatformGroupTrigger.REPLY,
                            PlatformGroupTrigger.COMMAND,
                            PlatformGroupTrigger.ALL,
                        ),
                    ),
                ),
            ),
            hosting = PlatformHostingSettings(mode = PlatformHostingMode.ALWAYS, autoReplyEnabled = true),
        )

        val enabledNewGroup = unconfigured.updateQrBotGroupRule("g_new") { it.copy(enabled = true) }
        assertEquals(PlatformPrivateMode.OWNER_ONLY, enabledNewGroup.rules.privateMode)
        val newRule = enabledNewGroup.rules.groupRules["g_new"]
        assertEquals(true, newRule?.enabled)
        assertNull(newRule?.memberIds)
        assertNull(newRule?.topicIds)
        assertEquals(setOf(PlatformGroupTrigger.MENTION), newRule?.triggers)

        val limitedNewGroup = enabledNewGroup.updateQrBotGroupRule("g_new") { it.copy(memberIds = emptySet()) }
        assertEquals(emptySet<String>(), limitedNewGroup.rules.groupRules["g_new"]?.memberIds)
        assertEquals(setOf(PlatformGroupTrigger.MENTION), limitedNewGroup.rules.groupRules["g_new"]?.triggers)

        val normalizedLegacy = unconfigured.updateQrBotGroupRule("g_legacy") { it.copy(enabled = true) }
        val legacyRule = normalizedLegacy.rules.groupRules["g_legacy"]
        assertEquals(setOf("m1"), legacyRule?.memberIds)
        assertNull(legacyRule?.topicIds)
        assertEquals(setOf(PlatformGroupTrigger.MENTION), legacyRule?.triggers)
    }

    @Test
    fun parseQrBotTimeValidatesHoursAndMinutes() {
        assertEquals(LocalTime.of(9, 5), parseQrBotTime("9:05"))
        assertEquals(LocalTime.of(22, 30), parseQrBotTime(" 22:30 "))
        assertNull(parseQrBotTime("24:00"))
        assertNull(parseQrBotTime("9:5"))
        assertNull(parseQrBotTime("invalid"))
    }
}

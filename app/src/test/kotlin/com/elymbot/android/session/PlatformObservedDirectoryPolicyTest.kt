package com.elymbot.android.session

import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformObservedDirectoryPolicyTest {
    private val directory = listOf(
        PlatformDirectoryEntry("private-user", PlatformDirectoryKind.USER, "Private user"),
        PlatformDirectoryEntry("group", PlatformDirectoryKind.GROUP, "Group"),
        PlatformDirectoryEntry("member", PlatformDirectoryKind.USER, "Member", parentId = "group"),
        PlatformDirectoryEntry("other-group", PlatformDirectoryKind.GROUP, "Other group"),
        PlatformDirectoryEntry("member", PlatformDirectoryKind.USER, "Member", parentId = "other-group"),
    )

    @Test
    fun officialBotDefaultsRequireOwnerAndKeepGroupsClosed() {
        val settings = qqOfficialAccountDefaults()

        assertTrue(settings.type == PlatformAccountType.BOT)
        assertTrue(settings.rules.privateMode == PlatformPrivateMode.OWNER_ONLY)
        assertTrue(settings.rules.groupRules.isEmpty())
    }

    @Test
    fun newPrivateAndGroupSourcesMustBelongToCurrentObservedDirectory() {
        val baseline = qqOfficialAccountDefaults()
        val selected = baseline.copy(rules = baseline.rules.copy(
            privateMode = PlatformPrivateMode.ALLOWLIST,
            privateUsers = setOf("private-user"),
            groupRules = mapOf("group" to PlatformGroupRules(
                memberIds = setOf("member"),
                triggers = setOf(PlatformGroupTrigger.MENTION),
            )),
        ))

        assertTrue(platformPolicyAdditionsAreObserved(baseline, selected, directory))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, selected, null))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, selected, directory - directory.first()))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, selected.copy(rules = selected.rules.copy(
            privateUsers = setOf("invented-private-user"),
        )), directory))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, selected.copy(rules = selected.rules.copy(
            groupRules = mapOf("invented-group" to requireNotNull(selected.rules.groupRules["group"])),
        )), directory))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, selected.copy(rules = selected.rules.copy(
            groupRules = mapOf("group" to PlatformGroupRules(memberIds = setOf("member"))),
        )), directory.filterNot { it.parentId == "group" }))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, baseline.copy(rules = baseline.rules.copy(
            users = setOf("private-user"),
        )), directory))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, baseline.copy(rules = baseline.rules.copy(
            administrators = setOf("private-user"), commandsTrigger = true,
        )), directory))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, baseline.copy(rules = baseline.rules.copy(
            communityUsers = setOf("private-user"),
        )), directory))
    }

    @Test
    fun newGroupCanAllowAllObservedMembersWithoutAllowingAnUnobservedGroup() {
        val baseline = qqOfficialAccountDefaults()
        val allObservedMembers = baseline.copy(rules = baseline.rules.copy(
            groupRules = mapOf("group" to PlatformGroupRules(
                memberIds = null,
                triggers = setOf(PlatformGroupTrigger.MENTION),
            )),
        ))

        assertTrue(platformPolicyAdditionsAreObserved(baseline, allObservedMembers, directory))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, allObservedMembers, null))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, allObservedMembers, directory.filterNot {
            it.kind == PlatformDirectoryKind.GROUP && it.id == "group"
        }))
        assertFalse(platformPolicyAdditionsAreObserved(baseline, allObservedMembers.copy(rules = allObservedMembers.rules.copy(
            groupRules = mapOf("group" to PlatformGroupRules(memberIds = null, triggers = setOf(PlatformGroupTrigger.REPLY))),
        )), directory))
    }

    @Test
    fun memberSelectionIsScopedAndClearingOrClosingDoesNotNeedFreshDirectory() {
        val baseline = qqOfficialAccountDefaults().copy(rules = qqOfficialAccountDefaults().rules.copy(
            groupRules = mapOf("group" to PlatformGroupRules(
                memberIds = setOf("member"),
                triggers = setOf(PlatformGroupTrigger.MENTION),
            )),
        ))
        val allMembers = baseline.copy(rules = baseline.rules.copy(
            groupRules = mapOf("group" to baseline.rules.groupRules.getValue("group").copy(memberIds = null)),
        ))
        val noMembers = baseline.copy(rules = baseline.rules.copy(
            groupRules = mapOf("group" to baseline.rules.groupRules.getValue("group").copy(memberIds = emptySet())),
        ))
        val newlySelected = allMembers.copy(rules = allMembers.rules.copy(
            groupRules = mapOf("group" to allMembers.rules.groupRules.getValue("group").copy(memberIds = setOf("member"))),
        ))
        val crossGroupSelection = allMembers.copy(rules = allMembers.rules.copy(
            groupRules = mapOf("group" to allMembers.rules.groupRules.getValue("group").copy(memberIds = setOf("other-member"))),
        ))
        val disabled = allMembers.copy(rules = allMembers.rules.copy(
            groupRules = mapOf("group" to allMembers.rules.groupRules.getValue("group").copy(enabled = false)),
        ))
        val disabledWithSelectedMember = baseline.copy(rules = baseline.rules.copy(
            groupRules = mapOf("group" to baseline.rules.groupRules.getValue("group").copy(enabled = false)),
        ))
        val reEnabledWithSameSelection = baseline
        val reEnabledWithNewSelection = baseline.copy(rules = baseline.rules.copy(
            groupRules = mapOf("group" to baseline.rules.groupRules.getValue("group").copy(
                memberIds = setOf("member", "new-member"),
            )),
        ))

        assertTrue(platformPolicyAdditionsAreObserved(baseline, allMembers, emptyList()))
        assertTrue(platformPolicyAdditionsAreObserved(baseline, noMembers, emptyList()))
        assertTrue(platformPolicyAdditionsAreObserved(allMembers, newlySelected, directory))
        assertFalse(platformPolicyAdditionsAreObserved(allMembers, newlySelected, directory.filterNot {
            it.id == "member" && it.parentId == "group"
        }))
        assertFalse(platformPolicyAdditionsAreObserved(allMembers, crossGroupSelection, directory))
        assertTrue(platformPolicyAdditionsAreObserved(allMembers, disabled, emptyList()))
        assertFalse(platformPolicyAdditionsAreObserved(disabledWithSelectedMember, reEnabledWithSameSelection, emptyList()))
        assertTrue(platformPolicyAdditionsAreObserved(disabledWithSelectedMember, reEnabledWithSameSelection,
            listOf(directory.first { it.kind == PlatformDirectoryKind.GROUP && it.id == "group" })))
        assertFalse(platformPolicyAdditionsAreObserved(disabledWithSelectedMember, reEnabledWithNewSelection,
            listOf(directory.first { it.kind == PlatformDirectoryKind.GROUP && it.id == "group" })))
        assertTrue(platformPolicyAdditionsAreObserved(disabledWithSelectedMember, reEnabledWithNewSelection,
            listOf(directory.first { it.kind == PlatformDirectoryKind.GROUP && it.id == "group" }) +
                PlatformDirectoryEntry("new-member", PlatformDirectoryKind.USER, "New member", parentId = "group")))
    }

    @Test
    fun temporarilyMissingExistingSourcesCanStillBeRemovedOrRetained() {
        val baseline = qqOfficialAccountDefaults().copy(rules = qqOfficialAccountDefaults().rules.copy(
            privateMode = PlatformPrivateMode.ALLOWLIST,
            privateUsers = setOf("private-user"),
            groupRules = mapOf("group" to PlatformGroupRules(
                memberIds = setOf("member"),
                triggers = setOf(PlatformGroupTrigger.MENTION),
            )),
        ))

        assertTrue(platformPolicyAdditionsAreObserved(baseline, baseline, emptyList()))
        assertTrue(platformPolicyAdditionsAreObserved(baseline, baseline.copy(rules = baseline.rules.copy(
            privateUsers = emptySet(), groupRules = emptyMap(),
        )), emptyList()))
    }

    @Test
    fun privateOwnerCannotBeSelectedFromGroupOnlyObservation() {
        val groupMember = directory.single { it.parentId == "group" }

        assertFalse(hasObservedPrivatePlatformUser(listOf(groupMember), groupMember.id))
        assertTrue(hasObservedPrivatePlatformUser(directory, "private-user"))
    }
}

package com.elymbot.android.session

import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind

/** A private QQ OpenID must have been observed outside a group before it can be selected. */
internal fun hasObservedPrivatePlatformUser(
    directory: List<PlatformDirectoryEntry>,
    userId: String,
): Boolean = directory.any { it.kind == PlatformDirectoryKind.USER && it.id == userId && it.parentId == null }

/**
 * Existing selections remain editable if a platform directory is temporarily incomplete. Any
 * newly granted identity must be present in the current, account-scoped observation snapshot.
 */
internal fun platformPolicyAdditionsAreObserved(
    previous: PlatformAccountSettings?,
    next: PlatformAccountSettings,
    directory: List<PlatformDirectoryEntry>?,
): Boolean {
    val rules = next.rules
    if (rules.privateMode !in setOf(PlatformPrivateMode.OWNER_ONLY, PlatformPrivateMode.ALLOWLIST, PlatformPrivateMode.DISABLED) ||
        rules.groups.isNotEmpty() || rules.groupMembers.isNotEmpty() ||
        !rules.publicGroupHistory.all { it in rules.groupRules } || rules.users.isNotEmpty() ||
        rules.administrators.isNotEmpty() || rules.communityUsers.isNotEmpty() || rules.readOnlyChannels.isNotEmpty() ||
        rules.commandsTrigger || rules.replyWhenPermissionDenied || rules.administratorPrivateBypass || rules.administratorGroupBypass ||
        rules.groupRules.values.any { it.enabled && it.triggers != setOf(PlatformGroupTrigger.MENTION) }
    ) return false

    val priorRules = previous?.rules ?: PlatformAdmissionRules()
    val newPrivateUsers = rules.privateUsers - priorRules.privateUsers
    val newlyEnabledGroups = rules.groupRules.mapNotNull { (groupId, group) ->
        groupId.takeIf { group.enabled && priorRules.groupRules[groupId]?.enabled == false }
    }
    val newGroups = (rules.groupRules.keys - priorRules.groupRules.keys) +
        (rules.publicGroupHistory - priorRules.publicGroupHistory) + newlyEnabledGroups
    val newMembersByGroup = rules.groupRules.mapNotNull { (groupId, group) ->
        val members = group.memberIds ?: return@mapNotNull null
        val oldMembers = priorRules.groupRules[groupId]?.memberIds
        val added = if (oldMembers == null) members else members - oldMembers
        added.takeIf { it.isNotEmpty() }?.let { groupId to it }
    }.toMap()

    if (newPrivateUsers.isEmpty() && newGroups.isEmpty() && newMembersByGroup.isEmpty()) return true
    val observed = directory ?: return false
    if (newPrivateUsers.any { !hasObservedPrivatePlatformUser(observed, it) }) return false
    if (newGroups.any { groupId -> observed.none { it.kind == PlatformDirectoryKind.GROUP && it.id == groupId } }) return false
    return newMembersByGroup.all { (groupId, memberIds) ->
        memberIds.all { memberId -> observed.any {
            it.kind == PlatformDirectoryKind.USER && it.id == memberId && it.parentId == groupId
        } }
    }
}

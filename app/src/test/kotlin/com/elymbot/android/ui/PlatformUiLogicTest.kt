package com.elymbot.android.ui

import com.elymbot.android.R
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqPlatformSettingsRejection
import org.junit.Assert.assertEquals
import org.junit.Test

class PlatformUiLogicTest {
    @Test
    fun qqPolicyIssueLabelMapsAllFiveRejectionsDistinctly() {
        assertEquals(
            R.string.elym_qq_reject_invalid_settings,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_SETTINGS),
        )
        assertEquals(
            R.string.elym_qq_reject_store_unavailable,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.SettingsUnavailable, QqPlatformSettingsRejection.STORE_UNAVAILABLE),
        )
        assertEquals(
            R.string.elym_qq_reject_invalid_keyword,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_KEYWORD_PATTERN),
        )
        assertEquals(
            R.string.elym_qq_reject_invalid_alias,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS),
        )
        assertEquals(
            R.string.elym_qq_reject_invalid_rate_limit,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.InvalidBinding, QqPlatformSettingsRejection.INVALID_RATE_LIMIT),
        )
        assertEquals(
            R.string.elym_qq_settings_conflict,
            qqPolicyIssueLabel(emptySet(), PlatformUiFailure.SettingsConflict, null),
        )
        assertEquals(
            R.string.elym_invalid_input,
            qqPolicyIssueLabel(setOf(R.string.elym_qq_private_rate), null, null),
        )
    }

    @Test
    fun qqDirectoryFailureMapsAllThreeReasons() {
        assertEquals(R.string.elym_qq_dir_not_connected, QqDirectoryFailure.NOT_CONNECTED.label)
        assertEquals(R.string.elym_qq_dir_unsupported, QqDirectoryFailure.UNSUPPORTED.label)
        assertEquals(R.string.elym_qq_dir_query_failed, QqDirectoryFailure.QUERY_FAILED.label)
    }

    @Test
    fun externalChannelLabelResDistinguishesQqGroupPrivateAndGeneric() {
        assertEquals(R.string.elym_channel_qq_group, externalChannelLabelRes("qq", ExternalConversationKind.GROUP))
        assertEquals(R.string.elym_channel_qq_private, externalChannelLabelRes("qq", ExternalConversationKind.PRIVATE))
        assertEquals(R.string.elym_external_conversation, externalChannelLabelRes("other", ExternalConversationKind.GROUP))
        assertEquals(R.string.elym_external_conversation, externalChannelLabelRes(null, null))
    }
}

package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.QqDirectoryEntry
import com.elymbot.core.contract.QqInboundCandidateObservation
import com.elymbot.core.contract.QqInboundCandidateObservationSink
import com.elymbot.core.contract.QqPlatformSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QqInboundCandidateObservationTest {
    @Test
    fun recordsOnlyIdentityMetadataBeforeWhitelistDenialForPrivateAndGroupMessages() = runBlocking {
        val adapter = QqOneBotInboundAdapter()
        val observed = mutableListOf<QqInboundCandidateObservation>()
        val observationSink = QqInboundCandidateObservationSink { observed += it }
        var hostCalls = 0
        val inboundSink = PlatformInboundSink {
            hostCalls += 1
            PlatformInboundResult.Accepted
        }
        val denied = QqPlatformSettings(whitelistEnabled = true)

        val privateResult = adapter.accept(
            payload = """{"post_type":"message","message_type":"private","self_id":"1000","user_id":"2000","message_id":"private-1","sender":{"nickname":"Private Name"},"message":[{"type":"text","data":{"text":"do not store this"}}]}""",
            configuration = denied,
            sink = inboundSink,
            candidateObservationSink = observationSink,
            verifiedAccountIdProvider = { "1000" },
        )
        val groupResult = adapter.accept(
            payload = """{"post_type":"message","message_type":"group","self_id":"1000","user_id":"3000","group_id":"4000","group_name":"Observed Group","message_id":"group-1","sender":{"card":"Member Card","nickname":"Member Nickname"},"message":[{"type":"text","data":{"text":"private body"}}]}""",
            configuration = denied,
            sink = inboundSink,
            candidateObservationSink = observationSink,
            verifiedAccountIdProvider = { "1000" },
        )

        assertEquals(QqOneBotIngressResult.Dropped(QqInboundDropReason.NOT_ALLOWED), privateResult)
        assertEquals(QqOneBotIngressResult.Dropped(QqInboundDropReason.NOT_ALLOWED), groupResult)
        assertEquals(
            listOf(
                QqInboundCandidateObservation(
                    accountId = "1000",
                    sender = QqDirectoryEntry(id = "2000", name = "Private Name"),
                ),
                QqInboundCandidateObservation(
                    accountId = "1000",
                    sender = QqDirectoryEntry(id = "3000", name = "Member Card"),
                    group = QqDirectoryEntry(id = "4000", name = "Observed Group"),
                ),
            ),
            observed,
        )
        assertEquals(0, hostCalls)
    }

    @Test
    fun skipsSelfUnverifiedAndMalformedIdentitiesAndKeepsMissingNamesAsIdsOnly() = runBlocking {
        val adapter = QqOneBotInboundAdapter()
        val observed = mutableListOf<QqInboundCandidateObservation>()
        val observationSink = QqInboundCandidateObservationSink { observed += it }
        val inboundSink = PlatformInboundSink { PlatformInboundResult.Accepted }

        adapter.accept(
            payload = privatePayload("self", "1000", "1000"),
            configuration = QqPlatformSettings(),
            sink = inboundSink,
            candidateObservationSink = observationSink,
            verifiedAccountIdProvider = { "1000" },
        )
        adapter.accept(
            payload = privatePayload("other-account", "2000", "9000"),
            configuration = QqPlatformSettings(),
            sink = inboundSink,
            candidateObservationSink = observationSink,
            verifiedAccountIdProvider = { "1000" },
        )
        adapter.accept(
            payload = privatePayload("invalid-sender", "not-a-qq-id", "1000"),
            configuration = QqPlatformSettings(),
            sink = inboundSink,
            candidateObservationSink = observationSink,
            verifiedAccountIdProvider = { "1000" },
        )
        adapter.accept(
            payload = privatePayload("missing-name", "2001", "1000"),
            configuration = QqPlatformSettings(),
            sink = inboundSink,
            candidateObservationSink = observationSink,
            verifiedAccountIdProvider = { null },
        )

        assertTrue(observed.isEmpty())

        adapter.accept(
            payload = privatePayload("fallback-name", "2002", "1000"),
            configuration = QqPlatformSettings(whitelistEnabled = true),
            sink = inboundSink,
            candidateObservationSink = observationSink,
            verifiedAccountIdProvider = { "1000" },
        )
        assertEquals(
            listOf(
                QqInboundCandidateObservation(
                    accountId = "1000",
                    sender = QqDirectoryEntry(id = "2002", name = null),
                ),
            ),
            observed,
        )
    }

    @Test
    fun observationFailureDoesNotChangeWhitelistAdmission() = runBlocking {
        val adapter = QqOneBotInboundAdapter()
        val result = adapter.accept(
            payload = privatePayload("sink-failure", "2000", "1000"),
            configuration = QqPlatformSettings(whitelistEnabled = true),
            sink = PlatformInboundSink { PlatformInboundResult.Accepted },
            candidateObservationSink = QqInboundCandidateObservationSink { error("database unavailable") },
            verifiedAccountIdProvider = { "1000" },
        )

        assertEquals(QqOneBotIngressResult.Dropped(QqInboundDropReason.NOT_ALLOWED), result)
    }

    private fun privatePayload(messageId: String, senderId: String, accountId: String): String =
        """{"post_type":"message","message_type":"private","self_id":"$accountId","user_id":"$senderId","message_id":"$messageId","message":[{"type":"text","data":{"text":"do not retain"}}]}"""
}

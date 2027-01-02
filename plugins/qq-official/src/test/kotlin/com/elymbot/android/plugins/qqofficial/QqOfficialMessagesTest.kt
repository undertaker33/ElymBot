package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformDirectoryKind
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOfficialMessagesTest {
    private val installation = ToolInstallationIdentity("qq-official", "synthetic-instance")
    private val account = QqOfficialAccount("app!unit", "synthetic-secret", "Unit Bot")

    @Test
    fun privateEventKeepsOpaqueIdsAndMapsMissingBotFlagToOther() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val event = event(
            """{"id":"message!c2c","timestamp":"2026-12-27T00:00:00Z","content":"hello","author":{"user_openid":"user!private"}}""",
        )
        messages.observeSource(QqOfficialMessages.EVENT_C2C, event)
        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)

        assertNotNull(envelope)
        assertEquals("message!c2c", envelope?.message?.messageId)
        assertEquals(account.appId, envelope?.message?.origin?.accountId)
        assertEquals("user!private", envelope?.message?.origin?.conversationId)
        assertEquals(PlatformMessageScene.PRIVATE, envelope?.message?.origin?.scene)
        assertEquals(PlatformMessageAuthorship.OTHER, envelope?.authorship)
        assertTrue(directory.snapshot().any { it.kind == PlatformDirectoryKind.USER && it.id == "user!private" && it.parentId == null })
    }

    @Test
    fun groupAtMemberIsScopedUnderGroupAndMapsMissingBotFlagToOther() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val event = event(
            """{"id":"message!group","content":"check this","group_openid":"group!one","author":{"member_openid":"member!one"}}""",
        )
        messages.observeSource(QqOfficialMessages.EVENT_GROUP_AT, event)
        val envelope = messages.parse(QqOfficialMessages.EVENT_GROUP_AT, event, account)

        assertNotNull(envelope)
        assertEquals(PlatformMessageScene.GROUP, envelope?.message?.origin?.scene)
        assertEquals("group!one", envelope?.message?.origin?.conversationId)
        assertEquals("member!one", envelope?.message?.origin?.actorId)
        assertEquals(PlatformMessageAuthorship.OTHER, envelope?.authorship)
        val member = directory.snapshot().single { it.kind == PlatformDirectoryKind.USER }
        assertEquals("member!one", member.id)
        assertEquals("group!one", member.parentId)
        val mention = envelope?.message?.segments?.filterIsInstance<AgentMessageSegment.Mention>()?.singleOrNull()
        assertEquals(account.appId, mention?.accountId)

        val explicitFalse = event("""{"id":"message!group-false","content":"check this","group_openid":"group!one","author":{"member_openid":"member!one","bot":false}}""")
        messages.observeSource(QqOfficialMessages.EVENT_GROUP_AT, explicitFalse)
        assertEquals(PlatformMessageAuthorship.OTHER, messages.parse(QqOfficialMessages.EVENT_GROUP_AT, explicitFalse, account)?.authorship)
    }

    @Test
    fun botEventsAreIgnoredAndDuplicateMessageIdsAreDropped() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val botEvent = event("""{"id":"bot-msg","content":"echo","author":{"user_openid":"bot-user","bot":true}}""")
        messages.observeSource(QqOfficialMessages.EVENT_C2C, botEvent)
        assertNull(messages.parse(QqOfficialMessages.EVENT_C2C, botEvent, account))
        assertFalse(directory.snapshot().any { it.id == "bot-user" })

        val humanEvent = event("""{"id":"same!id","content":"hello","author":{"user_openid":"user!one","bot":false}}""")
        assertEquals(PlatformMessageAuthorship.OTHER, messages.parse(QqOfficialMessages.EVENT_C2C, humanEvent, account)?.authorship)
        assertNull(messages.parse(QqOfficialMessages.EVENT_C2C, humanEvent, account))
    }

    @Test
    fun malformedBotFlagTypesAreRejected() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val malformedEvents = listOf(
            event("""{"id":"bad!bot-string","content":"hello","author":{"user_openid":"user!bad-string","bot":"false"}}"""),
            event("""{"id":"bad!bot-null","content":"hello","author":{"user_openid":"user!bad-null","bot":null}}"""),
            event("""{"id":"bad!bot-number","content":"hello","author":{"user_openid":"user!bad-number","bot":0}}"""),
        )
        malformedEvents.forEach { malformed ->
            messages.observeSource(QqOfficialMessages.EVENT_C2C, malformed)
            assertNull(messages.parse(QqOfficialMessages.EVENT_C2C, malformed, account))
        }
        assertFalse(directory.snapshot().any { it.id.startsWith("user!bad-") })
    }

    @Test
    fun missingSourceIdsAndUnknownEventTypesAreRejected() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val missingC2cSource = event("""{"id":"missing!c2c-user","content":"hello","author":{}}""")
        val missingGroupSource = event("""{"id":"missing!group-user","content":"hello","group_openid":"group!one","author":{}}""")
        val missingGroup = event("""{"id":"missing!group","content":"hello","author":{"member_openid":"member!one"}}""")
        val unknown = event("""{"id":"unknown!event","content":"hello","author":{"user_openid":"user!one","bot":false}}""")

        for ((type, data) in listOf(
            QqOfficialMessages.EVENT_C2C to missingC2cSource,
            QqOfficialMessages.EVENT_GROUP_AT to missingGroupSource,
            QqOfficialMessages.EVENT_GROUP_AT to missingGroup,
            "UNSUPPORTED_MESSAGE_EVENT" to unknown,
        )) {
            messages.observeSource(type, data)
            assertNull(messages.parse(type, data, account))
        }
        assertTrue(directory.snapshot().none { it.kind == PlatformDirectoryKind.USER })
    }

    @Test
    fun groupSelfEchoIsRejectedEvenWithValidMemberSource() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val echo = event("""{"id":"group!echo","content":"echo","group_openid":"group!one","author":{"member_openid":"member!bot","bot":true}}""")

        messages.observeSource(QqOfficialMessages.EVENT_GROUP_AT, echo)

        assertNull(messages.parse(QqOfficialMessages.EVENT_GROUP_AT, echo, account))
        assertTrue(directory.snapshot().none { it.kind == PlatformDirectoryKind.USER })
    }

    @Test
    fun resetClearsObservedSourceAndReplyContext() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val event = event("""{"id":"message!reset","content":"hello","author":{"user_openid":"user!one","bot":false}}""")
        messages.observeSource(QqOfficialMessages.EVENT_C2C, event)
        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)!!
        val route = envelope.message.origin
        val messageId = requireNotNull(envelope.message.messageId)

        assertTrue(messages.canReply(route, messageId))
        assertTrue(directory.snapshot().any { it.id == "user!one" })

        messages.reset()
        directory.clear()

        assertFalse(messages.canReply(route, messageId))
        assertTrue(directory.snapshot().isEmpty())
    }

    @Test
    fun replyReservationEnforcesPrivateAndGroupLimitsAndExpiry() {
        var now = NOW
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { now }
        val privateEvent = event("""{"id":"private!reply","content":"hi","author":{"user_openid":"user!one","bot":false}}""")
        val privateEnvelope = messages.parse(QqOfficialMessages.EVENT_C2C, privateEvent, account)!!
        val privateRoute = privateEnvelope.message.origin
        repeat(4) { index -> assertEquals(index + 1, messages.reserveReply(privateRoute, "private!reply")?.sequence) }
        assertNull(messages.reserveReply(privateRoute, "private!reply"))

        val groupEvent = event("""{"id":"group!reply","content":"hi","group_openid":"group!one","author":{"member_openid":"member!one","bot":false}}""")
        val groupEnvelope = messages.parse(QqOfficialMessages.EVENT_GROUP_AT, groupEvent, account)!!
        val groupRoute = groupEnvelope.message.origin
        repeat(5) { index -> assertEquals(index + 1, messages.reserveReply(groupRoute, "group!reply")?.sequence) }
        assertNull(messages.reserveReply(groupRoute, "group!reply"))

        now += QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS + 1
        assertFalse(messages.canReply(privateRoute, "private!reply"))
        assertFalse(messages.canReply(groupRoute, "group!reply"))
        assertNull(messages.reserveReply(privateRoute, "private!reply"))
        assertNull(messages.reserveReply(groupRoute, "group!reply"))
    }

    @Test
    fun mediaLeaseExistsOnlyWhileHostCopiesAcceptedEnvelope() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val leases = QqOfficialMediaLeases()
        val messages = QqOfficialMessages(installation, directory, leases) { NOW }
        val event = event(
            """{"id":"media!msg","content":"see image","author":{"user_openid":"user!one","bot":false},"attachments":[{"url":"https://cdn.example.invalid/image.png","content_type":"image/png","filename":"image.png","size":12}]}""",
        )
        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)!!
        val resource = (envelope.message.segments.single { it is AgentMessageSegment.Image } as AgentMessageSegment.Image).resource
        assertNotNull(leases.find(resource))
        messages.releaseMedia(envelope)
        assertNull(leases.find(resource))
    }

    @Test
    fun mixedTextImageAndVideoAttachmentsKeepSupportedOrderAndOwnership() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val leases = QqOfficialMediaLeases()
        val messages = QqOfficialMessages(installation, directory, leases) { NOW }
        val event = event(
            """{"id":"message!mixed","message_type":0,"timestamp":"2026-12-27T00:00:00Z","content":"look","author":{"user_openid":"user!one"},"attachments":[{"url":"https://cdn.example.invalid/one.png","content_type":"image/png","filename":"one.png","size":12},{"url":"https://cdn.example.invalid/clip.mp4","content_type":"video/mp4","filename":"clip.mp4","size":24}]}""",
        )
        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)!!

        assertEquals(listOf("Text", "Image", "Video"), envelope.message.segments.map { it::class.simpleName })
        assertEquals("look", (envelope.message.segments[0] as AgentMessageSegment.Text).value)
        val media = envelope.message.segments.filter {
            it is AgentMessageSegment.Image || it is AgentMessageSegment.Video
        }.map {
            when (it) {
                is AgentMessageSegment.Image -> it.resource
                is AgentMessageSegment.Video -> it.resource
                else -> error("Unexpected segment")
            }
        }
        assertTrue(media.all { it.scope?.conversationId == "user!one" && leases.find(it) != null })
        messages.releaseMedia(envelope)
        assertTrue(media.all { leases.find(it) == null })
    }

    @Test
    fun quotedMessageUsesOfficialReferenceIndicesAndRetainsQuotedElementContent() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val original = event(
            """{"id":"message!previous","message_type":0,"content":"previous source","message_scene":{"ext":["msg_idx=REFIDX_previous=="]},"author":{"user_openid":"user!one"}}""",
        )
        messages.parse(QqOfficialMessages.EVENT_C2C, original, account)!!
        val event = event(
            """{"id":"message!quoted","message_type":103,"content":"about this","message_scene":{"ext":["msg_idx=REFIDX_current==","ref_msg_idx=REFIDX_previous==","auth_token=never-expose-this"]},"author":{"user_openid":"user!one"},"msg_elements":[{"msg_idx":"REFIDX_previous==","message_type":0,"content":"quoted source"}]}""",
        )
        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)!!

        assertEquals("message!previous", envelope.message.reference?.messageId)
        assertEquals("REFIDX_current==", messages.referenceIndex(envelope.message.origin, "message!quoted"))
        assertEquals("REFIDX_previous==", messages.referenceIndex(envelope.message.origin, "message!previous"))
        assertNull(messages.referenceIndex(envelope.message.origin, "REFIDX_previous=="))
        assertEquals("message!previous", messages.messageIdForReferenceIndex(envelope.message.origin, "REFIDX_previous=="))
        val forward = envelope.message.segments.first() as AgentMessageSegment.Forward
        assertEquals("quoted source", (forward.messages.single().segments.single() as AgentMessageSegment.Text).value)
        assertTrue(envelope.message.segments.none { segment ->
            segment is AgentMessageSegment.Text && segment.value.contains("never-expose-this")
        })
        assertEquals("about this", envelope.message.segments.filterIsInstance<AgentMessageSegment.Text>().single().value)
    }

    @Test
    fun messageIdAloneIsNotSubstitutedForMissingOfficialQuoteIndex() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val event = event(
            """{"id":"message!quoted-no-index","message_type":103,"content":"about this","message_reference":{"message_id":"message!old"},"author":{"user_openid":"user!one"},"msg_elements":[{"message_type":0,"content":"quoted source"}]}""",
        )
        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)!!

        assertNull(envelope.message.reference)
        assertTrue(envelope.message.segments.any { it == AgentMessageSegment.Unknown("qq.reference.index") })
        assertNull(messages.referenceIndex(envelope.message.origin, "message!old"))
    }

    @Test
    fun validButUnobservedQuoteIndexDoesNotBecomeMessageId() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val event = event(
            """{"id":"message!unmapped-quote","message_type":103,"content":"about this","message_scene":{"ext":["ref_msg_idx=REFIDX_unobserved=="]},"message_reference":{"message_id":"message!raw-reference"},"author":{"user_openid":"user!one"},"msg_elements":[{"msg_idx":"REFIDX_unobserved==","message_type":0,"content":"quoted source"}]}""",
        )

        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)!!

        assertNull(envelope.message.reference)
        assertTrue(envelope.message.segments.any { it == AgentMessageSegment.Unknown("qq.reference.unavailable") })
        assertNull(messages.messageIdForReferenceIndex(envelope.message.origin, "REFIDX_unobserved=="))
        assertNull(messages.referenceIndex(envelope.message.origin, "message!raw-reference"))
    }

    @Test
    fun observedIndexFromAnotherPrivateTargetDoesNotResolveQuote() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val original = event(
            """{"id":"message!private-source","message_type":0,"content":"source","message_scene":{"ext":["msg_idx=REFIDX_private=="]},"author":{"user_openid":"user!one"}}""",
        )
        messages.parse(QqOfficialMessages.EVENT_C2C, original, account)!!
        val crossTargetQuote = event(
            """{"id":"message!cross-target-quote","message_type":103,"content":"quote","message_scene":{"ext":["ref_msg_idx=REFIDX_private=="]},"author":{"user_openid":"user!two"},"msg_elements":[{"msg_idx":"REFIDX_private==","message_type":0,"content":"source"}]}""",
        )

        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, crossTargetQuote, account)!!

        assertNull(envelope.message.reference)
        assertTrue(envelope.message.segments.any { it == AgentMessageSegment.Unknown("qq.reference.unavailable") })
        assertNull(messages.messageIdForReferenceIndex(envelope.message.origin, "REFIDX_private=="))
    }

    @Test
    fun conflictingObservedIndexDoesNotResolveEitherMessage() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val first = event(
            """{"id":"message!first","message_type":0,"content":"first","message_scene":{"ext":["msg_idx=REFIDX_collision=="]},"author":{"user_openid":"user!one"}}""",
        )
        val second = event(
            """{"id":"message!second","message_type":0,"content":"second","message_scene":{"ext":["msg_idx=REFIDX_collision=="]},"author":{"user_openid":"user!one"}}""",
        )
        messages.parse(QqOfficialMessages.EVENT_C2C, first, account)!!
        messages.parse(QqOfficialMessages.EVENT_C2C, second, account)!!
        val quote = event(
            """{"id":"message!conflict-quote","message_type":103,"content":"quote","message_scene":{"ext":["ref_msg_idx=REFIDX_collision=="]},"author":{"user_openid":"user!one"},"msg_elements":[{"msg_idx":"REFIDX_collision==","message_type":0,"content":"source"}]}""",
        )

        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, quote, account)!!

        assertNull(envelope.message.reference)
        assertTrue(envelope.message.segments.any { it == AgentMessageSegment.Unknown("qq.reference.unavailable") })
        assertNull(messages.messageIdForReferenceIndex(envelope.message.origin, "REFIDX_collision=="))
        assertNull(messages.referenceIndex(envelope.message.origin, "message!first"))
        assertNull(messages.referenceIndex(envelope.message.origin, "message!second"))
    }

    @Test
    fun videoShareCardAndUnknownMessageOrAttachmentTypesRemainVisibleAsTypedSegments() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val share = event(
            """{"id":"message!share","message_type":3,"author":{"user_openid":"user!one"},"ark_data":{"ark_type":"video_share","ark_name":"视频分享","fields":{"title":"Sample clip","desc":"Synthetic description","jump_url":"https://video.example.invalid/watch?id=sample"}}}""",
        )
        val shareEnvelope = messages.parse(QqOfficialMessages.EVENT_C2C, share, account)!!
        val card = shareEnvelope.message.segments.single() as AgentMessageSegment.Card
        assertEquals("Sample clip", card.title)
        assertEquals("https://video.example.invalid/watch?id=sample", card.url)
        assertTrue(card.description?.startsWith("video_share") == true)

        val unknown = event(
            """{"id":"message!unknown","message_type":999,"content":"visible text","author":{"user_openid":"user!one"},"attachments":[{"url":"https://cdn.example.invalid/blob.data","content_type":"application/x-opaque","filename":"blob.data","size":12}]}""",
        )
        val unknownEnvelope = messages.parse(QqOfficialMessages.EVENT_C2C, unknown, account)!!
        assertEquals("visible text", (unknownEnvelope.message.segments.first() as AgentMessageSegment.Text).value)
        assertTrue(unknownEnvelope.message.segments.any { it == AgentMessageSegment.Unknown("qq.attachment.application/x-opaque") })
        assertTrue(unknownEnvelope.message.segments.any { it == AgentMessageSegment.Unknown("qq.message_type.999") })
    }

    @Test
    fun groupMentionListIsObservedAndPreservedWithoutTreatingItAsBotIdentity() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val event = event(
            """{"id":"message!mentions","message_type":0,"content":"hello","group_openid":"group!one","author":{"member_openid":"member!sender"},"mentions":[{"member_openid":"member!mentioned","username":"Mentioned"}]}""",
        )
        messages.observeSource(QqOfficialMessages.EVENT_GROUP_AT, event)
        val envelope = messages.parse(QqOfficialMessages.EVENT_GROUP_AT, event, account)!!

        val mentions = envelope.message.segments.filterIsInstance<AgentMessageSegment.Mention>()
        assertEquals(listOf(account.appId, "member!mentioned"), mentions.map { it.accountId })
        assertTrue(directory.snapshot().any {
            it.kind == PlatformDirectoryKind.USER && it.parentId == "group!one" && it.id == "member!mentioned"
        })
    }

    @Test
    fun outboundReferenceIndexIsBoundToObservedRouteAndClearedOnReset() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val route = MessageRoute("qq-official", "user!one", account.appId, "user!one", installation, PlatformMessageScene.PRIVATE)
        messages.rememberOutboundMessage(route, "bot-message!one", "REFIDX_bot==")

        assertEquals("REFIDX_bot==", messages.referenceIndex(route, "bot-message!one"))
        assertEquals("bot-message!one", messages.messageIdForReferenceIndex(route, "REFIDX_bot=="))
        assertNull(messages.referenceIndex(route.copy(conversationId = "user!two"), "bot-message!one"))
        assertNull(messages.messageIdForReferenceIndex(route.copy(conversationId = "user!two"), "REFIDX_bot=="))
        assertNull(messages.referenceIndex(route, "unobserved-message"))
        messages.reset()
        assertNull(messages.referenceIndex(route, "bot-message!one"))
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_bot=="))
    }

    @Test
    fun expiredObservedReferenceIndexCannotResolveRawMessageId() {
        var now = NOW
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { now }
        val original = event(
            """{"id":"message!expires","message_type":0,"content":"source","message_scene":{"ext":["msg_idx=REFIDX_expires=="]},"author":{"user_openid":"user!one"}}""",
        )
        val source = messages.parse(QqOfficialMessages.EVENT_C2C, original, account)!!

        assertEquals("message!expires", messages.messageIdForReferenceIndex(source.message.origin, "REFIDX_expires=="))
        now += QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS + 1
        val quote = event(
            """{"id":"message!after-expiry","message_type":103,"content":"quote","message_scene":{"ext":["ref_msg_idx=REFIDX_expires=="]},"author":{"user_openid":"user!one"},"msg_elements":[{"msg_idx":"REFIDX_expires==","message_type":0,"content":"source"}]}""",
        )
        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, quote, account)!!

        assertNull(envelope.message.reference)
        assertTrue(envelope.message.segments.any { it == AgentMessageSegment.Unknown("qq.reference.unavailable") })
        assertNull(messages.messageIdForReferenceIndex(envelope.message.origin, "REFIDX_expires=="))
    }

    @Test
    fun referenceIndexCapacitySaturationFailsClosedButPreservesPassiveReplyAndReset() {
        var now = NOW
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { now }
        val passive = event(
            """{"id":"message!passive-context","message_type":0,"content":"reply context","author":{"user_openid":"user!one"}}""",
        )
        val passiveRoute = messages.parse(QqOfficialMessages.EVENT_C2C, passive, account)!!.message.origin
        val outgoingRoute = passiveRoute.copy(actorId = null)
        repeat(4_097) { index -> // One more than the bounded reference-index cache.
            messages.rememberOutboundMessage(outgoingRoute, "bot-message!$index", "REFIDX_$index==")
        }

        assertTrue(messages.canReply(passiveRoute, "message!passive-context"))
        assertEquals("REFIDX_1==", messages.referenceIndex(outgoingRoute, "bot-message!1"))
        assertNull(messages.messageIdForReferenceIndex(outgoingRoute, "REFIDX_0=="))
        messages.rememberOutboundMessage(outgoingRoute, "bot-message!reobserved", "REFIDX_0==")
        assertNull(messages.referenceIndex(outgoingRoute, "bot-message!reobserved"))
        assertNull(messages.messageIdForReferenceIndex(outgoingRoute, "REFIDX_0=="))

        messages.reset()
        messages.rememberOutboundMessage(outgoingRoute, "bot-message!fresh", "REFIDX_fresh==")
        assertEquals("bot-message!fresh", messages.messageIdForReferenceIndex(outgoingRoute, "REFIDX_fresh=="))

        messages.reset()
        repeat(4_097) { index -> // Overflow again so expiry of the saturation guard is exercised.
            messages.rememberOutboundMessage(outgoingRoute, "bot-expiry!$index", "REFIDX_expiry_$index==")
        }
        assertNull(messages.messageIdForReferenceIndex(outgoingRoute, "REFIDX_expiry_0=="))
        now += QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS + 1
        messages.rememberOutboundMessage(outgoingRoute, "bot-message!after-expiry", "REFIDX_expiry_0==")
        assertEquals("bot-message!after-expiry", messages.messageIdForReferenceIndex(outgoingRoute, "REFIDX_expiry_0=="))
    }

    @Test
    fun referenceIndexSaturationExtendsForValidObservationsUntilTheirTtlExpires() {
        var now = NOW
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { now }
        val route = MessageRoute("qq-official", "user!one", account.appId, "user!one", installation, PlatformMessageScene.PRIVATE)

        messages.rememberOutboundMessage(route, "bot-expired-first", "REFIDX_oldest==")
        now = NOW + QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS / 2
        repeat(4_095) { index ->
            messages.rememberOutboundMessage(route, "bot-fill!$index", "REFIDX_fill_$index==")
        }
        messages.rememberOutboundMessage(route, "bot-causes-overflow", "REFIDX_overflow==")

        val originalGuardExpiry = NOW + QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS
        now = originalGuardExpiry - 60_000L
        messages.rememberOutboundMessage(route, "bot-dropped-during-guard", "REFIDX_late_dropped==")
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_late_dropped=="))

        now = originalGuardExpiry + 1
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_late_dropped=="))
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_fill_0=="))

        val extendedGuardExpiry = originalGuardExpiry - 60_000L + QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS
        now = extendedGuardExpiry
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_late_dropped=="))

        now = extendedGuardExpiry + 1
        messages.rememberOutboundMessage(route, "bot-dropped-after-expiry", "REFIDX_late_dropped==")
        assertEquals("bot-dropped-after-expiry", messages.messageIdForReferenceIndex(route, "REFIDX_late_dropped=="))
    }

    @Test
    fun referenceIndexCollisionDuringSaturationCannotResolveAfterOldestEntryExpires() {
        var now = NOW
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { now }
        val route = MessageRoute("qq-official", "user!one", account.appId, "user!one", installation, PlatformMessageScene.PRIVATE)

        messages.rememberOutboundMessage(route, "bot-expired-first", "REFIDX_oldest==")
        now = NOW + QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS / 2
        messages.rememberOutboundMessage(route, "bot-retained-collision", "REFIDX_retained==")
        repeat(4_094) { index ->
            messages.rememberOutboundMessage(route, "bot-fill!$index", "REFIDX_fill_collision_$index==")
        }
        messages.rememberOutboundMessage(route, "bot-causes-overflow", "REFIDX_overflow==")

        val originalGuardExpiry = NOW + QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS
        now = originalGuardExpiry - 1
        messages.rememberOutboundMessage(route, "bot-collision-during-guard", "REFIDX_retained==")
        assertNull(messages.referenceIndex(route, "bot-retained-collision"))
        assertNull(messages.referenceIndex(route, "bot-collision-during-guard"))
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_retained=="))

        now = originalGuardExpiry + 1
        assertNull(messages.referenceIndex(route, "bot-retained-collision"))
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_retained=="))

        now = originalGuardExpiry - 1 + QqOfficialMessages.PRIVATE_REPLY_WINDOW_MS
        assertNull(messages.referenceIndex(route, "bot-retained-after-expiry"))
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_retained=="))

        now += 1
        messages.rememberOutboundMessage(route, "bot-retained-after-expiry", "REFIDX_retained==")
        assertEquals("bot-retained-after-expiry", messages.messageIdForReferenceIndex(route, "REFIDX_retained=="))
    }

    @Test
    fun ambiguousReferenceIndexSaturationFailsClosedUntilReset() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        val route = MessageRoute("qq-official", "user!one", account.appId, "user!one", installation, PlatformMessageScene.PRIVATE)
        repeat(2_049) { index -> // Each conflict creates two ambiguity markers.
            val messageId = "bot-conflict!$index"
            messages.rememberOutboundMessage(route, messageId, "REFIDX_${index}_first==")
            messages.rememberOutboundMessage(route, messageId, "REFIDX_${index}_second==")
        }

        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_0_first=="))
        messages.rememberOutboundMessage(route, "bot-conflict!reobserved", "REFIDX_0_first==")
        assertNull(messages.referenceIndex(route, "bot-conflict!reobserved"))
        assertNull(messages.messageIdForReferenceIndex(route, "REFIDX_0_first=="))

        messages.reset()
        messages.rememberOutboundMessage(route, "bot-conflict!fresh", "REFIDX_fresh==")
        assertEquals("bot-conflict!fresh", messages.messageIdForReferenceIndex(route, "REFIDX_fresh=="))
    }

    @Test
    fun deeplyNestedMessageElementsStopAtBoundAndKeepUnknownMarker() {
        val directory = QqOfficialDirectory().apply { activate(account.appId, account.botName) }
        val messages = QqOfficialMessages(installation, directory, QqOfficialMediaLeases()) { NOW }
        var nested = """{"message_type":0,"content":"leaf"}"""
        repeat(8) {
            nested = """{"message_type":102,"msg_elements":[$nested]}"""
        }
        val event = event(
            """{"id":"message!deep","message_type":102,"content":"root","author":{"user_openid":"user!one"},"msg_elements":[$nested]}""",
        )

        val envelope = messages.parse(QqOfficialMessages.EVENT_C2C, event, account)!!
        fun containsDepthLimit(segments: List<AgentMessageSegment>): Boolean = segments.any { segment ->
            segment == AgentMessageSegment.Unknown("qq.msg_elements.depth_limit") ||
                segment == AgentMessageSegment.Unknown("qq.msg_element.depth_limit") ||
                segment is AgentMessageSegment.Forward && segment.messages.any { containsDepthLimit(it.segments) }
        }

        assertEquals("root", envelope.message.segments.filterIsInstance<AgentMessageSegment.Text>().single().value)
        assertTrue(containsDepthLimit(envelope.message.segments))
    }

    private fun event(text: String) = requireNotNull(QqOfficialJson.parseObject(text.toByteArray()))

    private companion object { const val NOW = 1_800_000_000_000L }
}

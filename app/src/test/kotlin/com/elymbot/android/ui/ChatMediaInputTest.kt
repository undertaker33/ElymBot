package com.elymbot.android.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMediaInputTest {
    @Test
    fun interleavedTextAndMediaPreservesExactOriginalOrder() {
        var state = ChatDraftState()
        var draft = "第一段"

        val step1 = appendPickedMedia(
            currentState = state,
            currentDraftText = draft,
            candidates = listOf(
                PickedMediaCandidate("content://media/img-1", ChatMediaKind.IMAGE, "img-1.png", 1024L),
                PickedMediaCandidate("content://media/img-2", ChatMediaKind.IMAGE, "img-2.png", 2048L),
            ),
        )
        assertEquals(2, step1.addedCount)
        assertTrue(step1.draftCleared)
        assertEquals("", step1.remainingDraftText)
        state = step1.state
        draft = "第二段"

        val step2 = appendPickedMedia(
            currentState = state,
            currentDraftText = draft,
            candidates = listOf(
                PickedMediaCandidate("content://docs/clip.mp3", ChatMediaKind.AUDIO, "clip.mp3", 4096L),
                PickedMediaCandidate("content://docs/demo.mp4", ChatMediaKind.VIDEO, "demo.mp4", 8192L),
            ),
        )
        assertEquals(2, step2.addedCount)
        assertTrue(step2.draftCleared)
        state = step2.state
        draft = "第三段"

        val step3 = appendPickedMedia(
            currentState = state,
            currentDraftText = draft,
            candidates = listOf(
                PickedMediaCandidate("content://docs/notes.pdf", ChatMediaKind.FILE, "notes.pdf", 512L),
            ),
        )
        assertEquals(1, step3.addedCount)
        state = step3.state
        draft = "收尾"

        val validation = validateDraftForSubmission(state, draft)
        assertTrue(validation is ChatDraftValidationResult.Valid)
        val parts = (validation as ChatDraftValidationResult.Valid).parts
        assertEquals(
            listOf(
                ChatDraftSubmissionPart.Text("第一段"),
                ChatDraftSubmissionPart.Attachment("content://media/img-1", ChatMediaKind.IMAGE),
                ChatDraftSubmissionPart.Attachment("content://media/img-2", ChatMediaKind.IMAGE),
                ChatDraftSubmissionPart.Text("第二段"),
                ChatDraftSubmissionPart.Attachment("content://docs/clip.mp3", ChatMediaKind.AUDIO),
                ChatDraftSubmissionPart.Attachment("content://docs/demo.mp4", ChatMediaKind.VIDEO),
                ChatDraftSubmissionPart.Text("第三段"),
                ChatDraftSubmissionPart.Attachment("content://docs/notes.pdf", ChatMediaKind.FILE),
                ChatDraftSubmissionPart.Text("收尾"),
            ),
            parts,
        )
    }

    @Test
    fun leadingSlashTextStaysBeforeAttachments() {
        val result = appendPickedMedia(
            currentState = ChatDraftState(),
            currentDraftText = "/help 2",
            candidates = listOf(
                PickedMediaCandidate("android.resource://com.elymbot.android/1", ChatMediaKind.IMAGE),
            ),
        )

        assertEquals(1, result.addedCount)
        assertTrue(result.draftCleared)
        assertEquals("", result.remainingDraftText)
        assertEquals(2, result.state.segments.size)
        assertEquals("/help 2", (result.state.segments[0] as ChatDraftSegment.Text).text)
        assertTrue(result.state.segments[1] is ChatDraftSegment.Attachment)

        val second = appendPickedMedia(
            currentState = result.state,
            currentDraftText = "/note",
            candidates = listOf(
                PickedMediaCandidate("content://docs/a.txt", ChatMediaKind.FILE, "a.txt", 10L),
            ),
        )
        assertTrue(second.draftCleared)
        assertEquals("", second.remainingDraftText)
        assertEquals(4, second.state.segments.size)
        assertEquals("/note", (second.state.segments[2] as ChatDraftSegment.Text).text)
    }

    @Test
    fun mixedSegmentsPreserveWhitespaceAndNewlines() {
        val image = PickedMediaCandidate("content://media/1", ChatMediaKind.IMAGE)
        val first = appendPickedMedia(ChatDraftState(), "  /help\n ", listOf(image))
        val second = appendPickedMedia(first.state, " \n ", listOf(image.copy(uriString = "content://media/2")))
        assertEquals(
            listOf(
                ChatDraftSubmissionPart.Text("  /help\n "),
                ChatDraftSubmissionPart.Attachment("content://media/1", ChatMediaKind.IMAGE),
                ChatDraftSubmissionPart.Text(" \n "),
                ChatDraftSubmissionPart.Attachment("content://media/2", ChatMediaKind.IMAGE),
                ChatDraftSubmissionPart.Text(" tail \n"),
            ),
            buildDraftSubmissionParts(second.state, " tail \n"),
        )
    }

    @Test
    fun removingTrailingAttachmentRollsBackPrecedingTextSegmentAndPreservesRemainingOrder() {
        val added = appendPickedMedia(
            currentState = ChatDraftState(),
            currentDraftText = "先看图",
            candidates = listOf(
                PickedMediaCandidate("content://media/1", ChatMediaKind.IMAGE, "1.png", 100L),
            ),
        )
        assertEquals(2, added.state.segments.size)
        val imageId = added.state.segments[1].id

        // Empty current draft: removing the trailing attachment rolls preceding text back into input.
        val removedEmpty = removeDraftSegment(added.state, "", imageId)
        assertTrue(removedEmpty.state.segments.isEmpty())
        assertEquals("先看图", removedEmpty.restoredDraftText)

        // Non-empty current draft: removing the attachment keeps text chip visible until user pulls it back.
        val removedWithDraft = removeDraftSegment(added.state, "后续文字", imageId)
        assertEquals(1, removedWithDraft.state.segments.size)
        assertNull(removedWithDraft.restoredDraftText)

        val textId = removedWithDraft.state.segments.single().id
        val pulledBack = pullBackTrailingTextSegment(removedWithDraft.state, "后续文字", textId)
        assertTrue(pulledBack.state.segments.isEmpty())
        assertEquals("先看图\n后续文字", pulledBack.restoredDraftText)
    }

    @Test
    fun enforcesAllSixMediaLimitsWithExactBoundaries() {
        val mib = ChatMediaInputLimits.MiB

        // Single image 12 MiB exact vs +1 byte
        val exactImage = appendPickedMedia(
            ChatDraftState(),
            "",
            listOf(PickedMediaCandidate("content://img/1", ChatMediaKind.IMAGE, "ok.png", 12L * mib)),
        )
        assertEquals(1, exactImage.addedCount)
        assertNull(exactImage.primaryRejection)

        val oversizedImage = appendPickedMedia(
            ChatDraftState(),
            "保留文字",
            listOf(PickedMediaCandidate("content://img/big", ChatMediaKind.IMAGE, "big.png", 12L * mib + 1L)),
        )
        assertEquals(0, oversizedImage.addedCount)
        assertEquals(ChatMediaInputRejection.SingleImageSizeExceeded, oversizedImage.primaryRejection)
        assertFalse(oversizedImage.draftCleared)
        assertEquals("保留文字", oversizedImage.remainingDraftText)

        // Total images 24 MiB exact vs +1 byte
        val twoImages = appendPickedMedia(
            exactImage.state,
            "",
            listOf(PickedMediaCandidate("content://img/2", ChatMediaKind.IMAGE, "ok2.png", 12L * mib)),
        )
        assertEquals(1, twoImages.addedCount)

        val thirdImageOverTotal = appendPickedMedia(
            twoImages.state,
            "",
            listOf(PickedMediaCandidate("content://img/3", ChatMediaKind.IMAGE, "extra.png", 1L)),
        )
        assertEquals(0, thirdImageOverTotal.addedCount)
        assertEquals(ChatMediaInputRejection.ImageTotalSizeExceeded, thirdImageOverTotal.primaryRejection)

        // Audio / Video single item 100 MiB exact vs +1 byte
        val exactVideo = appendPickedMedia(
            ChatDraftState(),
            "",
            listOf(PickedMediaCandidate("content://vid/1", ChatMediaKind.VIDEO, "v.mp4", 100L * mib)),
        )
        assertEquals(1, exactVideo.addedCount)

        val oversizedAudio = appendPickedMedia(
            ChatDraftState(),
            "",
            listOf(PickedMediaCandidate("content://aud/big", ChatMediaKind.AUDIO, "a.wav", 100L * mib + 1L)),
        )
        assertEquals(0, oversizedAudio.addedCount)
        assertEquals(ChatMediaInputRejection.SingleAudioVideoSizeExceeded, oversizedAudio.primaryRejection)

        // File single item 32 MiB exact vs +1 byte
        val exactFile = appendPickedMedia(
            ChatDraftState(),
            "",
            listOf(PickedMediaCandidate("content://doc/1", ChatMediaKind.FILE, "f.pdf", 32L * mib)),
        )
        assertEquals(1, exactFile.addedCount)

        val oversizedFile = appendPickedMedia(
            ChatDraftState(),
            "",
            listOf(PickedMediaCandidate("content://doc/big", ChatMediaKind.FILE, "big.pdf", 32L * mib + 1L)),
        )
        assertEquals(0, oversizedFile.addedCount)
        assertEquals(ChatMediaInputRejection.SingleFileSizeExceeded, oversizedFile.primaryRejection)

        // Total attachments 150 MiB exact vs +1 byte
        val at150MiB = appendPickedMedia(
            exactVideo.state,
            "",
            listOf(PickedMediaCandidate("content://aud/50", ChatMediaKind.AUDIO, "a50.mp3", 50L * mib)),
        )
        assertEquals(1, at150MiB.addedCount)

        val over150MiB = appendPickedMedia(
            at150MiB.state,
            "",
            listOf(PickedMediaCandidate("content://doc/tiny", ChatMediaKind.FILE, "tiny.txt", 1L)),
        )
        assertEquals(0, over150MiB.addedCount)
        assertEquals(ChatMediaInputRejection.TotalAttachmentSizeExceeded, over150MiB.primaryRejection)

        // Max 32 segments per turn (including committed text + tail text)
        val thirtyTwoFiles = (1..32).map { idx ->
            PickedMediaCandidate("content://doc/$idx", ChatMediaKind.FILE, "f$idx.txt", 16L)
        }
        val at32 = appendPickedMedia(ChatDraftState(), "", thirtyTwoFiles)
        assertEquals(32, at32.addedCount)
        assertEquals(0, at32.rejectedCount)

        val thirtyThirdFile = appendPickedMedia(
            at32.state,
            "",
            listOf(PickedMediaCandidate("content://doc/33", ChatMediaKind.FILE, "f33.txt", 16L)),
        )
        assertEquals(0, thirtyThirdFile.addedCount)
        assertEquals(ChatMediaInputRejection.MaxPartsExceeded, thirtyThirdFile.primaryRejection)

        // Typing tail text when 32 segments already exist is rejected on submit validation.
        assertEquals(
            ChatDraftValidationResult.Rejected(ChatMediaInputRejection.MaxPartsExceeded),
            validateDraftForSubmission(at32.state, "第33段文字"),
        )
    }

    @Test
    fun partialBatchAcceptsValidItemsAndRejectsDisallowedSchemes() {
        val mib = ChatMediaInputLimits.MiB
        val result = appendPickedMedia(
            currentState = ChatDraftState(),
            currentDraftText = "前文",
            candidates = listOf(
                PickedMediaCandidate("https://evil.example/a.png", ChatMediaKind.IMAGE, "a.png", 100L),
                PickedMediaCandidate("content://img/oversize", ChatMediaKind.IMAGE, "oversize.png", 13L * mib),
                PickedMediaCandidate("content://img/valid", ChatMediaKind.IMAGE, "valid.png", 2L * mib),
            ),
        )
        assertEquals(1, result.addedCount)
        assertEquals(2, result.rejectedCount)
        assertEquals(ChatMediaInputRejection.UnsupportedSource, result.primaryRejection)
        assertTrue(result.draftCleared)
        assertEquals(2, result.state.segments.size)
        assertEquals("前文", (result.state.segments[0] as ChatDraftSegment.Text).text)
        assertEquals("content://img/valid", (result.state.segments[1] as ChatDraftSegment.Attachment).uriString)
    }

    @Test
    fun legacySingleSendRoutingPreservesCompatibilityAndUsesSendPartsForOrderedOrMultiMedia() {
        assertTrue(canUseLegacySingleSend(listOf(ChatDraftSubmissionPart.Text("hi"))))
        assertFalse(canUseLegacySingleSend(listOf(ChatDraftSubmissionPart.Attachment("content://1", ChatMediaKind.IMAGE))))
        assertFalse(
            canUseLegacySingleSend(
                listOf(
                    ChatDraftSubmissionPart.Attachment("content://1", ChatMediaKind.IMAGE),
                    ChatDraftSubmissionPart.Text("caption"),
                ),
            ),
        )

        // Text-before-image MUST route through sendParts to preserve order.
        assertFalse(
            canUseLegacySingleSend(
                listOf(
                    ChatDraftSubmissionPart.Text("before"),
                    ChatDraftSubmissionPart.Attachment("content://1", ChatMediaKind.IMAGE),
                ),
            ),
        )
        assertFalse(
            canUseLegacySingleSend(
                listOf(
                    ChatDraftSubmissionPart.Attachment("content://1", ChatMediaKind.IMAGE),
                    ChatDraftSubmissionPart.Attachment("content://2", ChatMediaKind.IMAGE),
                ),
            ),
        )
        assertFalse(canUseLegacySingleSend(listOf(ChatDraftSubmissionPart.Attachment("content://a", ChatMediaKind.AUDIO))))
        assertFalse(canUseLegacySingleSend(listOf(ChatDraftSubmissionPart.Attachment("content://v", ChatMediaKind.VIDEO))))
        assertFalse(canUseLegacySingleSend(listOf(ChatDraftSubmissionPart.Attachment("content://f", ChatMediaKind.FILE))))
        assertFalse(
            canUseLegacySingleSend(
                parts = listOf(ChatDraftSubmissionPart.Text("hi")),
                replyToMessageId = "msg-1",
            ),
        )
    }

    @Test
    fun sentDraftMatchesOrderedMultiPartEchoWithArchivedUrisAndTracksRepeatedSends() {
        val parts = listOf(
            ChatDraftSubmissionPart.Text("第一段"),
            ChatDraftSubmissionPart.Attachment("content://picker/img1", ChatMediaKind.IMAGE),
            ChatDraftSubmissionPart.Text("第二段"),
            ChatDraftSubmissionPart.Attachment("content://picker/vid1", ChatMediaKind.VIDEO),
        )
        val matchingEcho1 = ChatMessage(
            id = "u-1",
            text = "第一段 第二段",
            assistant = false,
            parts = listOf(
                ChatDisplayPart.Text("第一段"),
                ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.IMAGE, name = "archived-1.png"),
                ChatDisplayPart.Text("第二段"),
                ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.VIDEO, name = "archived-1.mp4"),
            ),
        )
        val wrongOrderMessage = ChatMessage(
            id = "u-wrong",
            assistant = false,
            parts = listOf(
                ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.IMAGE),
                ChatDisplayPart.Text("第一段"),
                ChatDisplayPart.Text("第二段"),
                ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.VIDEO),
            ),
        )
        val assistantMirror = matchingEcho1.copy(id = "a-1", assistant = true)

        val firstWatch = SentDraft.fromSubmissionParts(parts).watchNewEcho(
            messages = listOf(wrongOrderMessage, assistantMirror),
            pending = null,
        )
        assertFalse(firstWatch.hasNewEcho(listOf(wrongOrderMessage, assistantMirror)))
        assertTrue(firstWatch.hasNewEcho(listOf(wrongOrderMessage, assistantMirror, matchingEcho1)))

        // Consecutive identical send while first is already echoed requires a second distinct echo ID.
        val secondWatch = SentDraft.fromSubmissionParts(parts).watchNewEcho(
            messages = listOf(matchingEcho1),
            pending = firstWatch,
        )
        assertFalse(secondWatch.hasNewEcho(listOf(matchingEcho1)))
        assertTrue(secondWatch.hasNewEcho(listOf(matchingEcho1, matchingEcho1.copy(id = "u-2"))))
    }

    @Test
    fun sessionDraftStoreIsolatesSessionsAndRoundTripsSerialization() {
        val store = ChatSessionDraftStore()
        val sessionASegments = listOf(
            ChatDraftSegment.Text(1L, "第一行\n第二行"),
            ChatDraftSegment.Attachment(2L, "content://a/img.png", ChatMediaKind.IMAGE, "photo|1.png", 2048L),
            ChatDraftSegment.Attachment(3L, "content://a/doc.pdf", ChatMediaKind.FILE, null, null),
        )
        store.update(
            "session-a",
            ChatSessionDraftEntry(
                textFieldValue = TextFieldValue("尾巴草稿", TextRange(2, 4)),
                draftState = ChatDraftState(segments = sessionASegments, nextSegmentId = 4L),
            ),
        )
        store.update(
            "session-b",
            ChatSessionDraftEntry(
                textFieldValue = TextFieldValue("另一个会话", TextRange(5)),
                draftState = ChatDraftState(),
            ),
        )

        // Sessions remain strictly isolated.
        assertEquals(3, store.get("session-a").draftState.segments.size)
        assertTrue(store.get("session-b").draftState.segments.isEmpty())
        assertEquals("另一个会话", store.get("session-b").textFieldValue.text)

        // Round-trip encode/decode preserves every field accurately.
        val encoded = encodeChatSessionDraftStore(store)
        val restored = decodeChatSessionDraftStore(encoded)
        assertEquals(store.get("session-a"), restored.get("session-a"))
        assertEquals(store.get("session-b"), restored.get("session-b"))

        // Clear text only preserves attachments; clearIfMatches ignores modified draft.
        restored.clearTextOnlyIfMatches("session-a", "尾巴草稿")
        assertEquals("", restored.get("session-a").textFieldValue.text)
        assertEquals(3, restored.get("session-a").draftState.segments.size)

        restored.clearIfMatches("session-a", "不匹配", sessionASegments)
        assertEquals(3, restored.get("session-a").draftState.segments.size)

        restored.clearIfMatches("session-a", "", sessionASegments)
        assertTrue(restored.get("session-a").isEmpty)
        assertEquals("另一个会话", restored.get("session-b").textFieldValue.text)

        // Corrupted saved state degrades safely without throwing.
        assertTrue(decodeChatSessionDraftStore(listOf("bad", "data")).snapshot().isEmpty())
    }

    @Test
    fun composerControlStateHonorsDraftSegmentsInIdleAndHidesDuringActiveTurns() {
        val commands = mapOf(ChatCommand.Status to "status")

        val idleWithAttachment = resolveChatComposerControlState(
            conversation = Conversation(),
            isWritableConversation = true,
            writable = true,
            hasActiveDelivery = false,
            draftText = "",
            hasDraftSegments = true,
            commandNames = commands,
            submitting = false,
            controlling = false,
            stopping = false,
        )
        assertTrue(idleWithAttachment.attachmentsEnabled)
        assertEquals(ChatComposerActionKind.SendMessage, idleWithAttachment.rightAction?.kind)
        assertTrue(idleWithAttachment.rightAction?.enabled == true)
        assertEquals(ChatComposerActionKind.SendMessage, idleWithAttachment.imeSubmitAction)

        val runningWithAttachment = resolveChatComposerControlState(
            conversation = Conversation(generating = true, canPauseTurn = true, canSteerTurn = true),
            isWritableConversation = true,
            writable = true,
            hasActiveDelivery = false,
            draftText = "",
            hasDraftSegments = true,
            commandNames = commands,
            submitting = false,
            controlling = false,
            stopping = false,
        )
        assertFalse(runningWithAttachment.attachmentsEnabled)
        assertEquals(ChatComposerActionKind.PauseTurn, runningWithAttachment.rightAction?.kind)
        assertNull(runningWithAttachment.imeSubmitAction)

        val askUserWithAttachmentOnly = resolveChatComposerControlState(
            conversation = Conversation(generating = true, canAnswerAskUser = true),
            isWritableConversation = true,
            writable = true,
            hasActiveDelivery = false,
            draftText = "   ",
            hasDraftSegments = true,
            commandNames = commands,
            submitting = false,
            controlling = false,
            stopping = false,
        )
        assertFalse(askUserWithAttachmentOnly.attachmentsEnabled)
        assertEquals(ChatComposerActionKind.SendAskUserAnswer, askUserWithAttachmentOnly.rightAction?.kind)
        assertFalse(askUserWithAttachmentOnly.rightAction?.enabled == true)

        val readOnly = resolveChatComposerControlState(
            conversation = Conversation(readOnly = true),
            isWritableConversation = false,
            writable = false,
            hasActiveDelivery = false,
            draftText = "text",
            hasDraftSegments = true,
            commandNames = commands,
            submitting = false,
            controlling = false,
            stopping = false,
        )
        assertFalse(readOnly.rightAction?.enabled == true)
        assertNull(readOnly.imeSubmitAction)
    }
}

package com.elymbot.android.ui

import com.elymbot.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMediaPartsTest {
    @Test
    fun legacyPlainTextMessageResolvesSingleTextPartWithoutRichContent() {
        val message = ChatMessage(id = "m-plain", text = "Hello  \n  world")
        assertEquals(listOf(ChatDisplayPart.Text("Hello  \n  world")), resolveChatDisplayParts(message))
    }

    @Test
    fun legacyImageAndTextFallbackPreservesImageBeforeTextWhenPartsAreEmpty() {
        val fallback = resolveChatDisplayPartsCore(
            explicitParts = emptyList(),
            legacyImage = "legacy-image",
            legacyText = "Caption",
        ) { ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.IMAGE, name = it) }

        assertEquals(
            listOf(
                ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.IMAGE, name = "legacy-image"),
                ChatDisplayPart.Text("Caption"),
            ),
            fallback,
        )
    }

    @Test
    fun explicitPartsTakePrecedenceOverLegacyFieldsWithoutDuplication() {
        val explicit = listOf(
            ChatDisplayPart.Text("Before"),
            ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.IMAGE, name = "first.png"),
            ChatDisplayPart.Text("Between"),
            ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.VOICE),
            ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.AUDIO, name = "clip.mp3"),
            ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.VIDEO, name = "demo.mp4"),
            ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.FILE, name = "notes.pdf"),
            ChatDisplayPart.Unsupported("sticker"),
        )
        val resolved = resolveChatDisplayPartsCore(
            explicitParts = explicit,
            legacyImage = "legacy-duplicate",
            legacyText = "Before Between",
        ) { ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.IMAGE, name = it) }

        assertEquals(explicit, resolved)
    }

    @Test
    fun emptyTextSegmentsInsideExplicitPartsAreFilteredAndWhitespaceTextIsPreserved() {
        val partsWithEmpty = listOf(
            ChatDisplayPart.Text(""),
            ChatDisplayPart.Text("   "),
            ChatDisplayPart.Unsupported("poll"),
        )
        assertEquals(
            listOf(ChatDisplayPart.Text("   "), ChatDisplayPart.Unsupported("poll")),
            resolveChatDisplayParts(ChatMessage(id = "m-ws", parts = partsWithEmpty)),
        )

        val onlyEmptyText = ChatMessage(
            id = "m-fallback",
            text = "Legacy body",
            parts = listOf(ChatDisplayPart.Text("")),
        )
        assertEquals(listOf(ChatDisplayPart.Text("Legacy body")), resolveChatDisplayParts(onlyEmptyText))
    }

    @Test
    fun referencePreviewDeduplicatesSummaryTextAndPreservesMediaItemsInOrder() {
        val mediaVoice = ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.VOICE)
        val mediaFile = ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.FILE, name = "plan.docx")
        val unsupported = ChatDisplayPart.Unsupported("card")
        val reference = ChatMessageReference(
            messageId = "opaque-ref-1",
            author = "  Alice  ",
            text = "Quoted summary",
            parts = listOf(
                ChatDisplayPart.Text("Quoted summary"),
                mediaVoice,
                mediaFile,
                unsupported,
            ),
        )

        val preview = resolveChatReferencePreview(reference)
        assertEquals("Alice", preview.author)
        assertEquals(listOf(ChatDisplayPart.Text("Quoted summary"), mediaVoice, mediaFile, unsupported), preview.parts)
        assertNull(preview.thumbnailIndex)
        assertNull(preview.thumbnailUri)
        assertFalse(preview.isUnavailable)
    }

    @Test
    fun referencePreviewDerivesSummaryFromTextPartsWhenReferenceTextIsNull() {
        val reference = ChatMessageReference(
            messageId = "opaque-ref-2",
            author = "Bob",
            text = null,
            parts = listOf(
                ChatDisplayPart.Text("First"),
                ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.VIDEO, name = "clip.mp4"),
                ChatDisplayPart.Text("Second"),
            ),
        )

        val preview = resolveChatReferencePreview(reference)
        assertEquals("Bob", preview.author)
        assertEquals(
            listOf(ChatDisplayPart.Text("First"), ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.VIDEO, name = "clip.mp4"), ChatDisplayPart.Text("Second")),
            preview.parts,
        )
        assertFalse(preview.isUnavailable)
    }

    @Test
    fun referencePreviewBoundsTextAndSegmentCountWithoutReordering() {
        val image = ChatDisplayPart.Attachment(uri = null, kind = ChatMediaKind.IMAGE)
        val preview = resolveChatReferencePreview(ChatMessageReference(
            messageId = "bounded",
            parts = listOf(ChatDisplayPart.Text("a".repeat(300)), image) + List(20) { ChatDisplayPart.Unsupported("item") },
        ))
        assertEquals(8, preview.parts.size)
        assertEquals(ChatDisplayPart.Text("a".repeat(240)), preview.parts[0])
        assertEquals(image, preview.parts[1])
    }

    @Test
    fun oversizedReferenceRetainsItsNameAndLimitState() {
        val attachment = ChatDisplayPart.Attachment(null, ChatMediaKind.IMAGE, "large.png", tooLarge = true)
        val preview = resolveChatReferencePreview(ChatMessageReference(messageId = "ref", parts = listOf(attachment)))
        assertEquals(listOf(attachment), preview.parts)
        assertNull(preview.thumbnailIndex)
        assertNull(preview.thumbnailUri)
        assertFalse(preview.isUnavailable)
    }

    @Test
    fun emptyOrAuthorOnlyReferenceMarksPreviewAsUnavailableWithoutExposingMessageId() {
        val emptyPreview = resolveChatReferencePreview(ChatMessageReference(messageId = "secret-id-1"))
        assertNull(emptyPreview.author)
        assertTrue(emptyPreview.parts.isEmpty())
        assertTrue(emptyPreview.isUnavailable)

        val authorOnlyPreview = resolveChatReferencePreview(
            ChatMessageReference(
                messageId = "secret-id-2",
                author = "Charlie",
                text = "   ",
                parts = listOf(ChatDisplayPart.Text("  ")),
            ),
        )
        assertEquals("Charlie", authorOnlyPreview.author)
        assertTrue(authorOnlyPreview.parts.isEmpty())
        assertTrue(authorOnlyPreview.isUnavailable)
    }

    @Test
    fun sanitizationKeepsSafeNamesAndUrlTextWhileHidingPrivatePathsAndUris() {
        assertEquals("季度报告.pdf", sanitizeMediaDisplayName("  季度报告.pdf  "))
        assertEquals("voice clip 01.ogg", sanitizeMediaDisplayName("voice\nclip\t01.ogg"))
        assertEquals("https://example.com/report.pdf", sanitizeMediaDisplayName("https://example.com/report.pdf"))

        assertNull(sanitizeMediaDisplayName(null))
        assertNull(sanitizeMediaDisplayName("   \n\t "))
        assertNull(sanitizeMediaDisplayName("/data/user/0/com.elymbot.android/files/secret.pdf"))
        assertNull(sanitizeMediaDisplayName("/storage/emulated/0/Download/private.pdf"))
        assertNull(sanitizeMediaDisplayName("file:///data/user/0/com.elymbot.android/cache/img.png"))
        assertNull(sanitizeMediaDisplayName("content://com.elymbot.android.fileprovider/private/1"))
        assertNull(sanitizeMediaDisplayName("android.resource://com.elymbot.android/1"))
        assertNull(sanitizeMediaDisplayName("C:\\Users\\alice\\secret.txt"))
        assertNull(sanitizeMediaDisplayName("../secret.txt"))
        assertNull(sanitizeMediaDisplayName("~/secret.txt"))

        assertEquals("poll", sanitizeUnsupportedKind(" poll "))
        assertNull(sanitizeUnsupportedKind("/data/data/com.elymbot.android/files/blob"))
        assertNull(sanitizeReferenceAuthor("file:///data/user/0/com.elymbot.android/db"))
    }

    @Test
    fun allowedMediaUriSchemesExcludeNetworkAndScriptSchemes() {
        assertTrue(isAllowedChatMediaUriScheme("content"))
        assertTrue(isAllowedChatMediaUriScheme("CONTENT"))
        assertTrue(isAllowedChatMediaUriScheme("file"))
        assertTrue(isAllowedChatMediaUriScheme("android.resource"))

        assertFalse(isAllowedChatMediaUriScheme("http"))
        assertFalse(isAllowedChatMediaUriScheme("https"))
        assertFalse(isAllowedChatMediaUriScheme("javascript"))
        assertFalse(isAllowedChatMediaUriScheme("data"))
        assertFalse(isAllowedChatMediaUriScheme(null))
        assertFalse(isAllowedChatMediaUriScheme(""))
    }

    @Test
    fun mediaKindAndUnavailableResourcesMapAllFiveKindsDistinctly() {
        val availableLabels = ChatMediaKind.entries.map(::chatMediaKindLabelRes)
        val unavailableLabels = ChatMediaKind.entries.map(::chatMediaUnavailableLabelRes)

        assertEquals(5, availableLabels.toSet().size)
        assertEquals(5, unavailableLabels.toSet().size)
        assertTrue(availableLabels.toSet().intersect(unavailableLabels.toSet()).isEmpty())
        assertEquals(R.string.elym_media_voice, chatMediaKindLabelRes(ChatMediaKind.VOICE))
        assertEquals(R.string.elym_media_audio, chatMediaKindLabelRes(ChatMediaKind.AUDIO))
        assertEquals(R.string.elym_media_voice_unavailable, chatMediaUnavailableLabelRes(ChatMediaKind.VOICE))
        assertEquals(R.string.elym_media_audio_unavailable, chatMediaUnavailableLabelRes(ChatMediaKind.AUDIO))
    }
}

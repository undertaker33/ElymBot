package com.elymbot.android.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScrollAnchorTest {
    @Test
    fun initialNullPreviousReturnsInitial() {
        assertEquals(
            ChatTimelineUpdate.Initial,
            classifyChatTimelineUpdate(previousIds = null, currentIds = listOf("m1", "m2")),
        )
    }

    @Test
    fun purePrependReturnsPrependedWithZeroTailAppended() {
        assertEquals(
            ChatTimelineUpdate.Prepended(prependedCount = 3, tailAppendedCount = 0),
            classifyChatTimelineUpdate(
                previousIds = listOf("m4", "m5"),
                currentIds = listOf("m1", "m2", "m3", "m4", "m5"),
            ),
        )
    }

    @Test
    fun prependWithConcurrentTailAppendReportsBothCounts() {
        assertEquals(
            ChatTimelineUpdate.Prepended(prependedCount = 2, tailAppendedCount = 1),
            classifyChatTimelineUpdate(
                previousIds = listOf("m3", "m4"),
                currentIds = listOf("m1", "m2", "m3", "m4", "m5"),
            ),
        )
    }

    @Test
    fun pureTailAppendReturnsAppended() {
        assertEquals(
            ChatTimelineUpdate.Appended(tailAppendedCount = 2),
            classifyChatTimelineUpdate(
                previousIds = listOf("m1", "m2"),
                currentIds = listOf("m1", "m2", "m3", "m4"),
            ),
        )
    }

    @Test
    fun emptyPreviousSameIdsRollbackAndReplacementReturnOther() {
        assertEquals(
            ChatTimelineUpdate.Other,
            classifyChatTimelineUpdate(previousIds = emptyList(), currentIds = listOf("m1")),
        )
        assertEquals(
            ChatTimelineUpdate.Other,
            classifyChatTimelineUpdate(previousIds = listOf("m1", "m2"), currentIds = listOf("m1", "m2")),
        )
        assertEquals(
            ChatTimelineUpdate.Other,
            classifyChatTimelineUpdate(previousIds = listOf("m1", "m2", "m3"), currentIds = listOf("m1", "m2")),
        )
        assertEquals(
            ChatTimelineUpdate.Other,
            classifyChatTimelineUpdate(previousIds = listOf("m1", "m2"), currentIds = listOf("x0", "m1", "x2")),
        )
    }

    @Test
    fun consecutivePrependsBeforeConsumptionRetainOriginalIdentityOffsetAndResolveAgainstLatestList() {
        val state = ChatScrollAnchorState()
        val initial = listOf("m1", "m2", "m3")
        val batch2 = listOf("b1", "b2", "b3", "b4")
        val batch1 = listOf("a1", "a2", "a3")
        val rev1 = batch2 + initial
        val rev2 = batch1 + rev1

        var captureCalls = 0
        state.onMessagesCommitted(initial) {
            captureCalls += 1
            CapturedMessageAnchor(messageId = "m1", scrollOffset = 42)
        }
        assertEquals(0, captureCalls)
        assertNull(state.pendingAnchor)

        // First prepend captures original visible message m1 at offset 42.
        state.onMessagesCommitted(rev1) { prev ->
            captureCalls += 1
            assertEquals(initial, prev)
            CapturedMessageAnchor(messageId = "m1", scrollOffset = 42)
        }
        assertEquals(1, captureCalls)
        assertEquals(
            PendingChatScrollAnchor(messageId = "m1", scrollOffset = 42, purePrepend = true),
            state.pendingAnchor,
        )

        // Second prepend commits BEFORE first effect consumes; even if list still reports index 0 (b1),
        // pendingAnchor must NOT be overwritten and must resolve m1 to index 7 in rev2.
        state.onMessagesCommitted(rev2) { prev ->
            captureCalls += 1
            CapturedMessageAnchor(messageId = prev.first(), scrollOffset = 0)
        }
        assertEquals(1, captureCalls)
        assertEquals(
            PendingChatScrollAnchor(messageId = "m1", scrollOffset = 42, purePrepend = true),
            state.pendingAnchor,
        )

        val action = state.decideScrollAction(
            currentIds = rev2,
            itemCount = rev2.size,
            follow = true,
            hasRevealedSend = false,
        )
        assertEquals(
            ChatScrollAction.RestoreAnchor(
                anchor = PendingChatScrollAnchor(messageId = "m1", scrollOffset = 42, purePrepend = true),
                targetIndex = 7,
                timelineVersion = state.timelineVersion,
            ),
            action,
        )
    }

    @Test
    fun cancelledScrollEffectPreservesAnchorUntilLaterRevisionCompletes() = runBlocking {
        val state = ChatScrollAnchorState()
        val initial = listOf("m1", "m2", "m3")
        val rev1 = listOf("b1", "b2", "b3") + initial
        val rev2 = listOf("a1", "a2") + rev1

        state.onMessagesCommitted(initial) { error("initial commit should not capture") }
        state.onMessagesCommitted(rev1) { CapturedMessageAnchor("m1", 28) }

        val firstScrollGate = CompletableDeferred<Boolean>()
        val scrollTargets = mutableListOf<Pair<Int, Int>>()
        var follow = true

        val firstEffect = launch(start = CoroutineStart.UNDISPATCHED) {
            executeChatScrollAction(
                scrollState = state,
                currentIds = rev1,
                itemCount = rev1.size,
                follow = follow,
                hasRevealedSend = false,
                onConsumeRevealedSend = {},
                onFollowChanged = { follow = it },
                scrollToAnchor = { index, offset ->
                    scrollTargets += index to offset
                    firstScrollGate.await()
                },
                requestScrollToBottom = { error("pure prepend must not jump to bottom") },
            )
        }

        // While first scrollToItem is suspended, pendingAnchor is NOT cleared.
        assertEquals(listOf(3 to 28), scrollTargets)
        assertEquals(PendingChatScrollAnchor("m1", 28, purePrepend = true), state.pendingAnchor)

        // Second prepend cancels first effect before completion and commits rev2.
        firstEffect.cancelAndJoin()
        state.onMessagesCommitted(rev2) { error("must preserve existing pending anchor") }

        assertEquals(PendingChatScrollAnchor("m1", 28, purePrepend = true), state.pendingAnchor)
        assertTrue(follow)

        // Restarted effect resolves m1 against rev2 (index 5) and consumes ONLY after completion.
        val secondScrollGate = CompletableDeferred<Boolean>()
        val secondEffect = launch(start = CoroutineStart.UNDISPATCHED) {
            executeChatScrollAction(
                scrollState = state,
                currentIds = rev2,
                itemCount = rev2.size,
                follow = follow,
                hasRevealedSend = false,
                onConsumeRevealedSend = {},
                onFollowChanged = { follow = it },
                scrollToAnchor = { index, offset ->
                    scrollTargets += index to offset
                    secondScrollGate.await()
                },
                requestScrollToBottom = { error("pure prepend must not jump to bottom") },
            )
        }

        assertEquals(listOf(3 to 28, 5 to 28), scrollTargets)
        assertEquals(PendingChatScrollAnchor("m1", 28, purePrepend = true), state.pendingAnchor)

        secondScrollGate.complete(true)
        secondEffect.join()

        assertNull(state.pendingAnchor)
        assertFalse(follow)
    }

    @Test
    fun multiplePrependsWhileInactiveRestoreToLatestIndexWhenScreenBecomesCurrent() = runBlocking {
        val state = ChatScrollAnchorState()
        val initial = listOf("m1", "m2", "m3")
        val rev1 = listOf("b1", "b2") + initial
        val rev2 = listOf("a1", "a2", "a3") + rev1

        state.onMessagesCommitted(initial) { error("initial commit") }
        // Screen inactive (current == false): effects do not run, two prepends and a streaming update arrive.
        state.onMessagesCommitted(rev1) { CapturedMessageAnchor("m1", 31) }
        state.onMessagesCommitted(rev2) { error("must preserve existing pending anchor") }
        state.onMessagesCommitted(rev2.toList()) { error("streaming update with same IDs must not recapture") }

        assertEquals(PendingChatScrollAnchor("m1", 31, purePrepend = true), state.pendingAnchor)

        // Screen returns to current == true: executes against latest rev2 list.
        var restored: Pair<Int, Int>? = null
        var follow = true
        executeChatScrollAction(
            scrollState = state,
            currentIds = rev2,
            itemCount = rev2.size,
            follow = follow,
            hasRevealedSend = false,
            onConsumeRevealedSend = {},
            onFollowChanged = { follow = it },
            scrollToAnchor = { index, offset ->
                restored = index to offset
                true
            },
            requestScrollToBottom = { error("must restore anchor when returning to screen") },
        )

        assertEquals(5 to 31, restored)
        assertNull(state.pendingAnchor)
        assertFalse(follow)
    }

    @Test
    fun shortListPurePrependKeepsFollowTrueWhenCannotScrollForwardAfterRestore() = runBlocking {
        val state = ChatScrollAnchorState()
        val initial = listOf("m-anchor", "m-tail")
        val prepended = (1..10).map { "old-$it" } + initial

        state.onMessagesCommitted(initial) { error("initial commit should not capture") }
        state.onMessagesCommitted(prepended) { CapturedMessageAnchor("m-anchor", 0) }

        var follow = true
        var restoredTarget: Pair<Int, Int>? = null
        executeChatScrollAction(
            scrollState = state,
            currentIds = prepended,
            itemCount = prepended.size,
            follow = follow,
            hasRevealedSend = false,
            onConsumeRevealedSend = {},
            onFollowChanged = { follow = it },
            scrollToAnchor = { index, offset ->
                restoredTarget = index to offset
                false
            },
            requestScrollToBottom = { error("pure prepend should restore anchor first") },
        )

        assertEquals(10 to 0, restoredTarget)
        assertNull(state.pendingAnchor)
        assertTrue(follow)
    }

    @Test
    fun prependFollowedByTailAppendBeforeConsumptionPreservesAnchorWhenNotFollowingAndFollowsWhenFollowing() = runBlocking {
        val initial = listOf("m1", "m2")
        val afterPrepend = listOf("p1", "p2", "m1", "m2")
        val afterAppend = listOf("p1", "p2", "m1", "m2", "m3")

        // Case 1: user scrolled up (follow == false) -> still restores m1 at index 2.
        val readingState = ChatScrollAnchorState()
        readingState.onMessagesCommitted(initial) { error("initial commit") }
        readingState.onMessagesCommitted(afterPrepend) { CapturedMessageAnchor("m1", 19) }
        readingState.onMessagesCommitted(afterAppend) { error("tail append should not recapture") }
        assertEquals(
            PendingChatScrollAnchor("m1", 19, purePrepend = false),
            readingState.pendingAnchor,
        )

        var restored: Pair<Int, Int>? = null
        executeChatScrollAction(
            scrollState = readingState,
            currentIds = afterAppend,
            itemCount = afterAppend.size,
            follow = false,
            hasRevealedSend = false,
            onConsumeRevealedSend = {},
            onFollowChanged = {},
            scrollToAnchor = { index, offset ->
                restored = index to offset
                true
            },
            requestScrollToBottom = { error("must not jump to bottom while not following") },
        )
        assertEquals(2 to 19, restored)
        assertNull(readingState.pendingAnchor)

        // Case 2: user following at bottom (follow == true) -> follows newly appended tail and clears anchor.
        val followingState = ChatScrollAnchorState()
        followingState.onMessagesCommitted(initial) { error("initial commit") }
        followingState.onMessagesCommitted(afterPrepend) { CapturedMessageAnchor("m1", 0) }
        followingState.onMessagesCommitted(afterAppend) { error("tail append should not recapture") }

        var bottomScrollTarget: Int? = null
        executeChatScrollAction(
            scrollState = followingState,
            currentIds = afterAppend,
            itemCount = afterAppend.size,
            follow = true,
            hasRevealedSend = false,
            onConsumeRevealedSend = {},
            onFollowChanged = {},
            scrollToAnchor = { _, _ -> error("following bottom with new tail append should follow bottom") },
            requestScrollToBottom = { bottomScrollTarget = it },
        )
        assertEquals(afterAppend.size, bottomScrollTarget)
        assertNull(followingState.pendingAnchor)
    }

    @Test
    fun streamingTextUpdateWithUnchangedIdsPreservesUnconsumedPendingAnchor() {
        val state = ChatScrollAnchorState()
        val initial = listOf("m1", "m2")
        val prepended = listOf("p1", "p2", "m1", "m2")

        state.onMessagesCommitted(initial) { error("initial commit") }
        state.onMessagesCommitted(prepended) { CapturedMessageAnchor("m1", 12) }
        val versionBeforeStream = state.timelineVersion

        // Same IDs in a new list instance (streaming text update on m2).
        state.onMessagesCommitted(listOf("p1", "p2", "m1", "m2")) {
            error("unchanged IDs must not recapture")
        }

        assertEquals(versionBeforeStream, state.timelineVersion)
        assertEquals(PendingChatScrollAnchor("m1", 12, purePrepend = true), state.pendingAnchor)
    }

    @Test
    fun userDragClearsPendingAnchorAndSuppressesCaptureDuringDrag() {
        val state = ChatScrollAnchorState()
        val initial = listOf("m1", "m2")
        val rev1 = listOf("b1", "b2", "m1", "m2")
        val rev2 = listOf("a1", "a2", "b1", "b2", "m1", "m2")

        state.onMessagesCommitted(initial) { error("initial commit") }
        state.onMessagesCommitted(rev1) { CapturedMessageAnchor("m1", 15) }
        assertEquals(PendingChatScrollAnchor("m1", 15, purePrepend = true), state.pendingAnchor)

        // Starting a user drag immediately drops the unconsumed anchor and blocks programmatic scrolls.
        state.onUserDragStarted()
        assertTrue(state.isUserDragging)
        assertNull(state.pendingAnchor)
        assertEquals(
            ChatScrollAction.None,
            state.decideScrollAction(rev1, itemCount = rev1.size, follow = true, hasRevealedSend = false),
        )

        // A prepend arriving while dragging must not queue a stale anchor.
        state.onMessagesCommitted(rev2) { error("must not capture while user is dragging") }
        assertNull(state.pendingAnchor)

        state.onUserDragEnded()
        assertFalse(state.isUserDragging)
        assertNull(state.pendingAnchor)
    }

    @Test
    fun userInputInterruptingScrollToItemClearsAnchorWithoutSnappingLater() = runBlocking {
        val state = ChatScrollAnchorState()
        val initial = listOf("m1", "m2")
        val prepended = listOf("p1", "p2", "m1", "m2")

        state.onMessagesCommitted(initial) { error("initial commit") }
        state.onMessagesCommitted(prepended) { CapturedMessageAnchor("m1", 10) }

        var follow = true
        executeChatScrollAction(
            scrollState = state,
            currentIds = prepended,
            itemCount = prepended.size,
            follow = follow,
            hasRevealedSend = false,
            onConsumeRevealedSend = {},
            onFollowChanged = { follow = it },
            scrollToAnchor = { _, _ ->
                // Simulate Compose MutatorMutex throwing CancellationException when UserInput interrupts Default scroll
                // while the LaunchedEffect coroutine itself remains active.
                throw CancellationException("Current mutation had a higher priority")
            },
            requestScrollToBottom = { error("must not jump to bottom") },
        )

        assertNull(state.pendingAnchor)
        assertTrue(follow)
    }

    @Test
    fun rollbackClearsPendingAnchorAndRevealedSendOverridesPendingAnchor() = runBlocking {
        val rollbackState = ChatScrollAnchorState()
        rollbackState.onMessagesCommitted(listOf("m1", "m2", "m3")) { error("initial") }
        rollbackState.onMessagesCommitted(listOf("p1", "m1", "m2", "m3")) { CapturedMessageAnchor("m1", 8) }
        rollbackState.onMessagesCommitted(listOf("p1", "m1")) { error("rollback should not capture") }
        assertNull(rollbackState.pendingAnchor)

        val sendState = ChatScrollAnchorState()
        sendState.onMessagesCommitted(listOf("m1", "m2")) { error("initial") }
        val afterPrepend = listOf("p1", "m1", "m2")
        sendState.onMessagesCommitted(afterPrepend) { CapturedMessageAnchor("m1", 8) }

        var consumedSend = false
        var follow = false
        var bottomTarget: Int? = null
        executeChatScrollAction(
            scrollState = sendState,
            currentIds = afterPrepend,
            itemCount = afterPrepend.size,
            follow = follow,
            hasRevealedSend = true,
            onConsumeRevealedSend = { consumedSend = true },
            onFollowChanged = { follow = it },
            scrollToAnchor = { _, _ -> error("revealedSend should scroll to bottom instead of anchor") },
            requestScrollToBottom = { bottomTarget = it },
        )

        assertNull(sendState.pendingAnchor)
        assertTrue(consumedSend)
        assertTrue(follow)
        assertEquals(afterPrepend.size, bottomTarget)
    }

    @Test
    fun staleTimelineVersionDoesNotConsumeNewerRevisionPendingAnchor() {
        val state = ChatScrollAnchorState()
        state.onMessagesCommitted(listOf("m1", "m2")) { error("initial") }
        state.onMessagesCommitted(listOf("b1", "m1", "m2")) { CapturedMessageAnchor("m1", 5) }
        val anchor = state.pendingAnchor!!
        val oldVersion = state.timelineVersion

        state.onMessagesCommitted(listOf("a1", "b1", "m1", "m2")) { error("must preserve existing anchor") }
        val newVersion = state.timelineVersion

        // Attempting to consume using the stale version leaves the pending anchor intact.
        state.consumePendingAnchor(anchor, oldVersion)
        assertEquals(anchor, state.pendingAnchor)

        // Consuming with the matching current version clears it.
        state.consumePendingAnchor(anchor, newVersion)
        assertNull(state.pendingAnchor)
    }
}

package com.elymbot.android.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.elymbot.android.MainActivity
import com.elymbot.android.R
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QrBotUserPickerSheetTest {
    // Pre-grant POST_NOTIFICATIONS on API 33+ before MainActivity launches so its startup
    // onPostResume permission prompt never steals foreground focus on a fresh install.
    private val notificationPermission: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    private val compose = createAndroidComposeRule<MainActivity>(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        },
    )

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationPermission).around(compose)

    private fun string(resId: Int): String = compose.activity.getString(resId)

    private fun selectedCountLabel(count: Int): String =
        compose.activity.resources.getQuantityString(R.plurals.qr_bot_selected_count, count, count)

    private fun syntheticPrivateDirectory(count: Int): List<PlatformDirectoryEntry> =
        (1..count).map { index ->
            val tag = index.toString().padStart(2, '0')
            PlatformDirectoryEntry(
                id = "user_$tag",
                kind = PlatformDirectoryKind.USER,
                title = "Contact-$tag",
                parentId = null,
            )
        }

    @Test
    fun longListCapsHeightAt75PercentAndKeepsHeaderFixedWhileScrolling() {
        val longCandidates = buildQrBotPickerCandidates(syntheticPrivateDirectory(36), setOf("user_01", "user_36"))
        val shortCandidates = buildQrBotPickerCandidates(syntheticPrivateDirectory(2), emptySet())
        var useLongList by mutableStateOf(false)
        val title = string(R.string.qr_bot_allowlist)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = false) {
                    QrBotUserPickerSheet(
                        title = title,
                        candidates = if (useLongList) longCandidates else shortCandidates,
                        selectedIds = if (useLongList) setOf("user_01", "user_36") else emptySet(),
                        singleSelect = false,
                        isGroupMember = false,
                        enabled = true,
                        onDismiss = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        val surfaceNode = compose.onNodeWithTag(QrBotPickerSurfaceTag).assertIsDisplayed()
        val titleNode = compose.onNodeWithText(title).assertIsDisplayed()
        val listMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.onNode(listMatcher).assertIsDisplayed()
        val dialogHeightPx = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot.height
        val shortSurfaceHeightPx = surfaceNode.fetchSemanticsNode().boundsInRoot.height

        compose.runOnIdle { useLongList = true }
        compose.waitForIdle()

        val longSurfaceBounds = surfaceNode.fetchSemanticsNode().boundsInRoot
        val longListNode = compose.onNode(listMatcher).assertIsDisplayed()
        val longListBounds = longListNode.fetchSemanticsNode().boundsInRoot
        val headerTopBefore = titleNode.fetchSemanticsNode().boundsInRoot.top
        val allTabNode = compose.onNodeWithText(string(R.string.qr_bot_picker_all)).assertIsDisplayed()
        val tabTopBefore = allTabNode.fetchSemanticsNode().boundsInRoot.top

        // Surface bounds include top drag handle, header, tabs, list, bottom padding, and insets.
        assertTrue(
            "Surface top (${longSurfaceBounds.top}) must enclose drag handle above title ($headerTopBefore)",
            longSurfaceBounds.top < headerTopBefore,
        )
        assertTrue(
            "Surface bottom (${longSurfaceBounds.bottom}) must enclose bottom padding/insets below list (${longListBounds.bottom})",
            longSurfaceBounds.bottom > longListBounds.bottom,
        )
        assertTrue(
            "Short list surface ($shortSurfaceHeightPx) should adapt below long list surface (${longSurfaceBounds.height})",
            shortSurfaceHeightPx < longSurfaceBounds.height,
        )
        assertTrue(
            "Full sheet surface height (${longSurfaceBounds.height}) must not exceed 75% of available dialog height ($dialogHeightPx)",
            longSurfaceBounds.height <= dialogHeightPx * 0.75f + 1f,
        )

        longListNode.performScrollToIndex(35)
        compose.waitForIdle()

        compose.onNodeWithText("Contact-36").assertIsDisplayed()
        titleNode.assertIsDisplayed()
        allTabNode.assertIsDisplayed()
        assertEquals(headerTopBefore, titleNode.fetchSemanticsNode().boundsInRoot.top, 2f)
        assertEquals(tabTopBefore, allTabNode.fetchSemanticsNode().boundsInRoot.top, 2f)
    }

    @Test
    fun filterTabsSearchFocusAndNicknameOrGroupCardMatching() {
        val entries = listOf(
            PlatformDirectoryEntry(
                id = "member_1",
                kind = PlatformDirectoryKind.USER,
                title = "CardAlpha",
                parentId = "group_1",
                username = "NickBravo",
            ),
            PlatformDirectoryEntry(
                id = "member_2",
                kind = PlatformDirectoryKind.USER,
                title = "CardGamma",
                parentId = "group_1",
                username = "NickDelta",
            ),
        )
        val selected = setOf("member_1", "absent_99")
        val candidates = buildQrBotPickerCandidates(entries, selected)
        val title = string(R.string.qr_bot_allowlist)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = false) {
                    QrBotUserPickerSheet(
                        title = title,
                        candidates = candidates,
                        selectedIds = selected,
                        singleSelect = false,
                        isGroupMember = true,
                        enabled = true,
                        onDismiss = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        // All -> Selected -> All tab switch
        compose.onNode(hasText("CardAlpha") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText("CardGamma") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText("absent_99") and !hasSetTextAction()).assertIsDisplayed()

        compose.onNodeWithText(string(R.string.qr_bot_picker_selected)).performClick()
        compose.onNode(hasText("CardAlpha") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText("absent_99") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText("CardGamma") and !hasSetTextAction()).assertDoesNotExist()

        compose.onNodeWithText(string(R.string.qr_bot_picker_all)).performClick()
        compose.onNode(hasText("CardGamma") and !hasSetTextAction()).assertIsDisplayed()

        // Expand search field and assert focus is acquired after TextField attachment
        val searchToggle = compose.onNodeWithContentDescription(string(R.string.qr_bot_picker_filter_desc))
        searchToggle.performClick()
        val searchInput = compose.onNode(
            hasContentDescription(string(R.string.qr_bot_picker_filter_group_hint)) and hasSetTextAction(),
        )
        searchInput.assertIsDisplayed()
        compose.waitForIdle()
        searchInput.assertIsFocused()

        // Filter by nickname (secondaryName) then by group card (displayName)
        searchInput.performTextInput("NickBravo")
        compose.onNode(hasText("CardAlpha") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText("CardGamma") and !hasSetTextAction()).assertDoesNotExist()

        searchInput.performTextReplacement("CardGamma")
        compose.onNode(hasText("CardGamma") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText("CardAlpha") and !hasSetTextAction()).assertDoesNotExist()

        // Collapse search clears query and restores full list
        searchToggle.performClick()
        searchInput.assertDoesNotExist()
        compose.onNode(hasText("CardAlpha") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText("CardGamma") and !hasSetTextAction()).assertIsDisplayed()
    }

    @Test
    fun multiSelectTogglesImmediatelyUpdatesCountAndRemovesAbsentSelection() {
        val entries = syntheticPrivateDirectory(3)
        var selected by mutableStateOf(setOf("user_01", "absent_01"))
        var open by mutableStateOf(true)
        val title = string(R.string.qr_bot_allowlist)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = false) {
                    if (open) {
                        val candidates = buildQrBotPickerCandidates(entries, selected)
                        QrBotUserPickerSheet(
                            title = title,
                            candidates = candidates,
                            selectedIds = selected,
                            singleSelect = false,
                            isGroupMember = false,
                            enabled = true,
                            onDismiss = { open = false },
                            onToggleMulti = { id ->
                                selected = if (id in selected) selected - id else selected + id
                            },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText(selectedCountLabel(2)).assertIsDisplayed()

        val row2 = compose.onNode(hasText("Contact-02") and isToggleable())
        row2.assertIsOff().performClick()
        compose.waitForIdle()
        assertTrue(open)
        assertEquals(setOf("user_01", "absent_01", "user_02"), selected)
        row2.assertIsOn()
        compose.onNodeWithText(selectedCountLabel(3)).assertIsDisplayed()

        // Absent selected entry can be tapped to remove immediately
        compose.onNode(hasText("absent_01") and isToggleable()).assertIsOn().performClick()
        compose.waitForIdle()
        assertEquals(setOf("user_01", "user_02"), selected)
        compose.onNodeWithText("absent_01").assertDoesNotExist()
        compose.onNodeWithText(selectedCountLabel(2)).assertIsDisplayed()

        // Deselect Contact-02 immediately
        row2.performClick()
        compose.waitForIdle()
        assertEquals(setOf("user_01"), selected)
        row2.assertIsOff()
        compose.onNodeWithText(selectedCountLabel(1)).assertIsDisplayed()
    }

    @Test
    fun singleSelectOwnerPicksOrUnbindsAndDismissesImmediately() {
        val entries = syntheticPrivateDirectory(2)
        val candidates = buildQrBotPickerCandidates(entries, emptySet())
        var owner by mutableStateOf<String?>(null)
        var open by mutableStateOf(true)
        var unboundCount = 0
        val title = string(R.string.qr_bot_owner)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = false) {
                    if (open) {
                        QrBotUserPickerSheet(
                            title = title,
                            candidates = candidates,
                            selectedIds = setOfNotNull(owner),
                            singleSelect = true,
                            isGroupMember = false,
                            enabled = true,
                            onDismiss = { open = false },
                            onSelectSingle = { chosen -> owner = chosen },
                            onUnbindSingle = {
                                owner = null
                                unboundCount += 1
                            },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText(string(R.string.qr_bot_picker_unbind)).assertDoesNotExist()
        compose.onNodeWithText("Contact-01").performClick()
        compose.waitUntil(3_000) { !open }
        assertEquals("user_01", owner)
        compose.onNodeWithText(title).assertDoesNotExist()

        // Reopen with bound owner -> Unlink action appears and dismisses immediately
        compose.runOnIdle { open = true }
        compose.waitForIdle()
        compose.onNodeWithText(string(R.string.qr_bot_picker_unbind)).assertIsDisplayed().performClick()
        compose.waitUntil(3_000) { !open }
        assertEquals(null, owner)
        assertEquals(1, unboundCount)
        compose.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun dragDismissesInStandardModeAndClosesWithoutAnimationFramesInReducedMotion() {
        val candidates = buildQrBotPickerCandidates(syntheticPrivateDirectory(3), emptySet())
        var open by mutableStateOf(true)
        var reduced by mutableStateOf(false)
        val title = string(R.string.qr_bot_allowlist)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = reduced) {
                    if (open) {
                        QrBotUserPickerSheet(
                            title = title,
                            candidates = candidates,
                            selectedIds = emptySet(),
                            singleSelect = false,
                            isGroupMember = false,
                            enabled = true,
                            onDismiss = { open = false },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        // Standard mode: short slow downward drag below 86dp threshold rebounds to expanded position
        val dialogHeightPx = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot.height
        val surfaceNode = compose.onNodeWithTag(QrBotPickerSurfaceTag).assertIsDisplayed()
        val titleNode = compose.onNodeWithText(title).assertIsDisplayed()
        val topBeforeShortDrag = surfaceNode.fetchSemanticsNode().boundsInRoot.top
        val shortDragPx = with(compose.density) { 36.dp.toPx() }
        titleNode.performTouchInput {
            down(center)
            moveBy(Offset(0f, shortDragPx), delayMillis = 320L)
        }
        val topMidDrag = surfaceNode.fetchSemanticsNode().boundsInRoot.top
        assertTrue("Sheet surface should follow short downward drag", topMidDrag > topBeforeShortDrag)
        titleNode.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue("Short drag below threshold must rebound and stay open", open)
        titleNode.assertIsDisplayed()
        assertEquals(topBeforeShortDrag, surfaceNode.fetchSemanticsNode().boundsInRoot.top, 2f)

        // Standard mode: downward drag on header past threshold dismisses sheet
        val availableBelowHeaderPx = (dialogHeightPx - titleNode.fetchSemanticsNode().boundsInRoot.top)
            .coerceAtLeast(with(compose.density) { 120.dp.toPx() })
        val dragPx = minOf(with(compose.density) { 180.dp.toPx() }, availableBelowHeaderPx * 0.8f)
        titleNode.performTouchInput {
            down(center)
            moveBy(Offset(0f, dragPx), delayMillis = 180L)
            up()
        }
        compose.waitUntil(3_000) { !open }
        compose.onNodeWithText(title).assertDoesNotExist()

        // Reduced motion mode while rule MotionDurationScale = 1f: opens expanded & drag dismisses without animation delay
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle {
                reduced = true
                open = true
            }
            compose.mainClock.advanceTimeBy(64)
            val heading = compose.onNodeWithText(title)
            val initialTop = heading.getUnclippedBoundsInRoot().top
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals(initialTop, heading.getUnclippedBoundsInRoot().top)

            heading.performTouchInput {
                down(center)
                moveBy(Offset(0f, dragPx), delayMillis = 120L)
                up()
            }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(64)
            assertFalse(open)
            compose.onNodeWithText(title).assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}

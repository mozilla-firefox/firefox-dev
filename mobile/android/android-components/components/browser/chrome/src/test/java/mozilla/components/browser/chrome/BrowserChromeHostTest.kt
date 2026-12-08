/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import android.content.Context
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type.displayCutout
import androidx.core.view.WindowInsetsCompat.Type.ime
import androidx.core.view.WindowInsetsCompat.Type.navigationBars
import androidx.core.view.WindowInsetsCompat.Type.statusBars
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mozilla.components.browser.chrome.BrowserChromeState.ScrollLock.ActiveAccessibilityServices
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.compose.engine.WebContent
import mozilla.components.compose.engine.WebContentState
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

private const val HOST = "host"
private const val CONTENT = "content"
private const val OVERLAY = "overlay"
private const val TOP_BARS = "topBars"
private const val TOP_STICKY = "topSticky"
private const val BOTTOM_STICKY = "bottomSticky"
private const val BOTTOM_STICKY_SECOND = "bottomStickySecond"
private const val BOTTOM_BARS = "bottomBars"
private const val SNACKBAR = "snackbar"

@RunWith(AndroidJUnit4::class)
class BrowserChromeHostTest {
    @get:Rule val composeRule = createComposeRule()

    private lateinit var store: BrowserStore
    private lateinit var engineView: FakeEngineView
    private lateinit var webContentState: WebContentState
    private lateinit var chromeState: BrowserChromeState
    private lateinit var composeView: View

    @Before
    fun setup() {
        store = BrowserStore()
        engineView = FakeEngineView(testContext)
        webContentState = WebContentState(engineView)
        chromeState = BrowserChromeState()
    }

    private val hostHeight: Dp
        get() = composeRule.onNodeWithTag(HOST).getBoundsInRoot().height

    private val hostWidth: Dp
        get() = composeRule.onNodeWithTag(HOST).getBoundsInRoot().width

    private fun px(dp: Dp): Int = with(composeRule.density) { dp.roundToPx() }

    @Test
    fun `bar slot bounds with top and bottom bars at hiddenFraction 0 and 1`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(
                    webContentState,
                    store,
                    Target.SelectedTab,
                    modifier = Modifier.testTag(CONTENT),
                )
            }
        }

        composeRule.onNodeWithTag(TOP_BARS).assertTopPositionInRootIsEqualTo(0.dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - 60.dp)

        composeRule.runOnIdle { chromeState.layoutState.hiddenFraction = 1f }

        composeRule.onNodeWithTag(TOP_BARS).assertTopPositionInRootIsEqualTo((-50).dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight)
    }

    @Test
    fun `content bounds per mode Dynamic, Fixed, and Hidden`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(
                    webContentState,
                    store,
                    Target.SelectedTab,
                    modifier = Modifier.testTag(CONTENT),
                )
            }
        }

        // Dynamic: full height, placed below visible top bars.
        composeRule.onNodeWithTag(CONTENT).assertTopPositionInRootIsEqualTo(50.dp)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight)

        // Fixed: fits between top and bottom bars.
        composeRule.runOnIdle { chromeState.scrollLocks.add(ActiveAccessibilityServices) }
        composeRule.onNodeWithTag(CONTENT).assertTopPositionInRootIsEqualTo(50.dp)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - 110.dp)

        // Hidden: full height from top 0, bars not displayed.
        composeRule.runOnIdle { chromeState.isVisible = false }
        composeRule.onNodeWithTag(CONTENT).assertTopPositionInRootIsEqualTo(0.dp)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight)
        composeRule.onNodeWithTag(TOP_BARS).assertIsNotDisplayed()
        composeRule.onNodeWithTag(BOTTOM_BARS).assertIsNotDisplayed()
    }

    @Test
    fun `scrolling and swiping cause no recomposition of slots and no content re-measurement`() {
        var contentRecompositions = 0
        var topBarRecompositions = 0
        var topStickyRecompositions = 0
        var bottomStickyRecompositions = 0
        var bottomBarRecompositions = 0
        var snackbarRecompositions = 0
        var contentMeasures = 0

        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = {
                    SideEffect { topBarRecompositions++ }
                    Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS))
                },
                topStickyBars = {
                    SideEffect { topStickyRecompositions++ }
                    Box(Modifier.fillMaxWidth().height(20.dp).testTag(TOP_STICKY))
                },
                bottomStickyBars = {
                    SideEffect { bottomStickyRecompositions++ }
                    Box(Modifier.fillMaxWidth().height(20.dp).testTag(BOTTOM_STICKY))
                },
                bottomBars = {
                    SideEffect { bottomBarRecompositions++ }
                    Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS))
                },
                snackbarHost = {
                    SideEffect { snackbarRecompositions++ }
                    Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR))
                },
            ) {
                SideEffect { contentRecompositions++ }
                Box(
                    Modifier.fillMaxSize().layout { measurable, constraints ->
                        contentMeasures++
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
                    }
                ) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, contentRecompositions)
        assertEquals(1, topBarRecompositions)
        assertEquals(1, topStickyRecompositions)
        assertEquals(1, bottomStickyRecompositions)
        assertEquals(1, bottomBarRecompositions)
        assertEquals(1, snackbarRecompositions)
        assertEquals(1, contentMeasures)

        repeat(10) {
            composeRule.runOnIdle { engineView.verticalScrollDelta.tryEmit(5f) }
            composeRule.waitForIdle()
        }

        composeRule.onNodeWithTag(HOST).performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 120f, durationMillis = 100L)
        }
        composeRule.waitForIdle()

        assertEquals(1, contentRecompositions)
        assertEquals(1, topBarRecompositions)
        assertEquals(1, topStickyRecompositions)
        assertEquals(1, bottomStickyRecompositions)
        assertEquals(1, bottomBarRecompositions)
        assertEquals(1, snackbarRecompositions)
        assertEquals(1, contentMeasures)
        assertTrue(chromeState.hiddenFraction > 0f)
        assertTrue(engineView.verticalClippingCalls.isNotEmpty())
    }

    @Test
    fun `sticky bars are shown and shorten the content by their combined height`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                topStickyBars = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(TOP_STICKY)) },
                bottomStickyBars = { Box(Modifier.fillMaxWidth().height(40.dp).testTag(BOTTOM_STICKY)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(
                    webContentState,
                    store,
                    Target.SelectedTab,
                    modifier = Modifier.testTag(CONTENT),
                )
            }
        }

        composeRule.onNodeWithTag(TOP_STICKY).assertTopPositionInRootIsEqualTo(50.dp)
        composeRule.onNodeWithTag(BOTTOM_STICKY).assertTopPositionInRootIsEqualTo(hostHeight - 100.dp)
        composeRule.onNodeWithTag(CONTENT).assertTopPositionInRootIsEqualTo(80.dp)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - 70.dp)
    }

    @Test
    fun `engine sync sets dynamic toolbar max height once, updates clipping with hiddenFraction, and Hidden sets 0`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        val expectedMaxHeight = px(50.dp) + px(60.dp)
        assertEquals(listOf(expectedMaxHeight), engineView.maxHeightCalls)
        assertTrue(engineView.verticalClippingCalls.isEmpty())

        composeRule.runOnIdle { chromeState.layoutState.hiddenFraction = 0.5f }
        composeRule.waitForIdle()
        assertEquals(listOf(expectedMaxHeight), engineView.maxHeightCalls)
        assertEquals(listOf(-(px(50.dp) / 2 + px(60.dp) / 2)), engineView.verticalClippingCalls)

        composeRule.runOnIdle { chromeState.isVisible = false }
        composeRule.waitForIdle()
        assertEquals(listOf(expectedMaxHeight, 0), engineView.maxHeightCalls)
    }

    @Test
    fun `expand and collapse animate hiddenFraction to 0 and 1`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { chromeState.collapse() }
        composeRule.mainClock.advanceTimeBy(350L)
        composeRule.waitForIdle()
        assertEquals(1f, chromeState.hiddenFraction, 0.001f)

        composeRule.runOnIdle { chromeState.expand() }
        composeRule.mainClock.advanceTimeBy(350L)
        composeRule.waitForIdle()
        assertEquals(0f, chromeState.hiddenFraction, 0.001f)
    }

    @Test
    fun `swipe through whole stack moves top bars and content by swipe minus slop`() {
        var touchSlopPx = 0f
        composeRule.setContent {
            touchSlopPx = LocalViewConfiguration.current.touchSlop
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
            ) {
                WebContent(
                    webContentState,
                    store,
                    Target.SelectedTab,
                    modifier = Modifier.testTag(CONTENT),
                )
            }
        }
        composeRule.waitForIdle()

        val initialContentTop = composeRule.onNodeWithTag(CONTENT).getBoundsInRoot().top
        val movePx = px(30.dp) + touchSlopPx

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(centerX, centerY))
            moveBy(Offset(0f, -movePx))
        }
        composeRule.mainClock.advanceTimeByFrame()

        assertEquals(30f / 50f, chromeState.hiddenFraction, 0.05f)
        val newContentTop = composeRule.onNodeWithTag(CONTENT).getBoundsInRoot().top
        assertEquals(initialContentTop.value - 30f, newContentTop.value, 2.5f)
    }

    @Test
    fun `bottom-only bars at bottom edge collapse after fast swipe`() {
        var touchSlopPx = 0f
        composeRule.setContent {
            touchSlopPx = LocalViewConfiguration.current.touchSlop
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(120.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        engineView.canScrollDown = false

        val flickDistance = px(30.dp) + touchSlopPx
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag(HOST).performTouchInput {
            swipeUp(startY = centerY, endY = centerY - flickDistance, durationMillis = 30L)
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(chromeState.hiddenFraction > 0f)
        assertTrue(chromeState.hiddenFraction < 0.5f)

        composeRule.mainClock.advanceTimeBy(450L)
        assertEquals(1f, chromeState.hiddenFraction, 0.001f)
    }

    @Test
    fun `swipes do nothing in DynamicShowing, Hidden, and when page cannot scroll`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        // DynamicShowing
        composeRule.runOnIdle { chromeState.disableScrolling() }
        composeRule.onNodeWithTag(HOST).performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 200f, durationMillis = 100L)
        }
        assertEquals(0f, chromeState.hiddenFraction, 0f)

        // Hidden
        composeRule.runOnIdle {
            chromeState.enableScrolling()
            chromeState.isVisible = false
        }
        composeRule.onNodeWithTag(HOST).performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 200f, durationMillis = 100L)
        }
        assertEquals(0f, chromeState.hiddenFraction, 0f)

        // Neither direction can scroll
        composeRule.runOnIdle {
            chromeState.isVisible = true
            engineView.inputResultDetail = handledNotScrollableResult()
        }
        composeRule.onNodeWithTag(HOST).performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 200f, durationMillis = 100L)
        }
        assertEquals(0f, chromeState.hiddenFraction, 0f)
    }

    @Test
    fun `Fixed mode places bars at Fixed bounds in the same frame without advancing the clock`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(
                    webContentState,
                    store,
                    Target.SelectedTab,
                    modifier = Modifier.testTag(CONTENT),
                )
            }
        }
        composeRule.runOnIdle { chromeState.layoutState.hiddenFraction = 0.6f }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { chromeState.scrollLocks.add(ActiveAccessibilityServices) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(TOP_BARS).assertTopPositionInRootIsEqualTo(0.dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - 60.dp)
        composeRule.onNodeWithTag(CONTENT).assertTopPositionInRootIsEqualTo(50.dp)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - 110.dp)
    }

    @Test
    fun `tap on empty area of bottom bar does not reach FakeEngineView or start a gesture`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        engineView.touchActions.clear()

        val bottomBounds = composeRule.onNodeWithTag(BOTTOM_BARS).getBoundsInRoot()
        val startX = with(composeRule.density) { (bottomBounds.left + bottomBounds.right).toPx() / 2f }
        val startY = with(composeRule.density) { (bottomBounds.top + bottomBounds.bottom).toPx() / 2f }

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(startX, startY))
            moveBy(Offset(0f, -150f))
            up()
        }
        composeRule.waitForIdle()

        assertTrue(engineView.touchActions.isEmpty())
        assertEquals(0f, chromeState.hiddenFraction, 0f)
    }

    @Test
    fun `keyboard shortens content in Dynamic and Fixed, leaves Hidden unchanged, and skips re-measure mid-animation`() {
        var contentMeasures = 0
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                topStickyBars = { Box(Modifier.fillMaxWidth().height(20.dp).testTag(TOP_STICKY)) },
                bottomStickyBars = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(BOTTOM_STICKY)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                Box(
                    Modifier.fillMaxSize().testTag(CONTENT).layout { measurable, constraints ->
                        contentMeasures++
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
                    }
                ) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }
        composeRule.waitForIdle()
        val initialMeasures = contentMeasures
        val imeHeight = 200.dp
        val imePx = px(imeHeight)

        // Simulate IME show animation: prepare -> apply target -> start -> mid-progress (ime != target).
        val animation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300L)
        val targetInsets = WindowInsetsCompat.Builder().setInsets(ime(), Insets.of(0, 0, 0, imePx)).build()
        val midInsets = WindowInsetsCompat.Builder().setInsets(ime(), Insets.of(0, 0, 0, imePx / 2)).build()
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationPrepare(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
            composeView.dispatchWindowInsetsAnimationStart(
                animation,
                WindowInsetsAnimation.Bounds(
                    android.graphics.Insets.NONE,
                    android.graphics.Insets.of(0, 0, 0, imePx),
                ),
            )
            composeView.dispatchWindowInsetsAnimationProgress(midInsets.toWindowInsets()!!, listOf(animation))
        }
        composeRule.waitForIdle()

        // Mid-animation: content height did not change and content was not re-measured.
        assertEquals(initialMeasures, contentMeasures)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - 50.dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - 100.dp - 60.dp)

        // End of IME animation: ime == target -> content shrinks once.
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationProgress(targetInsets.toWindowInsets()!!, listOf(animation))
            composeView.dispatchWindowInsetsAnimationEnd(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - imeHeight - 50.dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - imeHeight - 60.dp)

        // Fixed mode: content ends at the top of the bottom bars above the keyboard (excluding sticky + dynamic bars).
        composeRule.runOnIdle { chromeState.scrollLocks.add(ActiveAccessibilityServices) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - imeHeight - 160.dp)

        // Hidden mode: ignores keyboard and fills host.
        composeRule.runOnIdle { chromeState.isVisible = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test
    fun `content slot consumes removed IME once settled while preserving overlap during show animation`() {
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                Box(Modifier.fillMaxSize().testTag(CONTENT)) {
                    WebContent(webContentState, store, Target.SelectedTab)
                    Box(
                        Modifier.fillMaxSize()
                            .windowInsetsPadding(
                                ComposeWindowInsets.ime.exclude(ComposeWindowInsets.navigationBarsIgnoringVisibility)
                            )
                            .testTag(OVERLAY)
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val imeHeight = 200.dp
        val imePx = px(imeHeight)
        val animation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300L)
        val targetInsets = WindowInsetsCompat.Builder().setInsets(ime(), Insets.of(0, 0, 0, imePx)).build()
        val midInsets = WindowInsetsCompat.Builder().setInsets(ime(), Insets.of(0, 0, 0, imePx / 2)).build()

        // Mid-animation: content is still full height, so child sees the overlap (imeHeight / 2).
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationPrepare(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
            composeView.dispatchWindowInsetsAnimationStart(
                animation,
                WindowInsetsAnimation.Bounds(
                    android.graphics.Insets.NONE,
                    android.graphics.Insets.of(0, 0, 0, imePx),
                ),
            )
            composeView.dispatchWindowInsetsAnimationProgress(midInsets.toWindowInsets()!!, listOf(animation))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight)
        composeRule.onNodeWithTag(OVERLAY).assertHeightIsEqualTo(hostHeight - imeHeight / 2)

        // Settled: content shrank by imeHeight and consumed it, so child padding is 0.
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationProgress(targetInsets.toWindowInsets()!!, listOf(animation))
            composeView.dispatchWindowInsetsAnimationEnd(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - imeHeight)
        composeRule.onNodeWithTag(OVERLAY).assertHeightIsEqualTo(hostHeight - imeHeight)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test
    fun `keyboard covers the content without consuming it when isContentResizedByKeyboard is false`() {
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                Box(Modifier.fillMaxSize().testTag(CONTENT)) {
                    WebContent(webContentState, store, Target.SelectedTab)
                    Box(Modifier.fillMaxSize().imePadding()) {
                        Box(Modifier.fillMaxSize().testTag(OVERLAY))
                    }
                }
            }
        }
        composeRule.runOnIdle { chromeState.isContentResizedByKeyboard = false }
        composeRule.waitForIdle()

        val imeHeight = 200.dp
        val imePx = px(imeHeight)
        val animation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300L)
        val targetInsets = WindowInsetsCompat.Builder().setInsets(ime(), Insets.of(0, 0, 0, imePx)).build()
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationPrepare(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
            composeView.dispatchWindowInsetsAnimationStart(
                animation,
                WindowInsetsAnimation.Bounds(
                    android.graphics.Insets.NONE,
                    android.graphics.Insets.of(0, 0, 0, imePx),
                ),
            )
            composeView.dispatchWindowInsetsAnimationProgress(targetInsets.toWindowInsets()!!, listOf(animation))
            composeView.dispatchWindowInsetsAnimationEnd(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
        }
        composeRule.waitForIdle()

        // Settled keyboard: the content keeps its height and the bottom bars sit above the keyboard.
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - imeHeight - 60.dp)
        // The keyboard insets are not consumed, so a child with imePadding() pads by the whole keyboard.
        composeRule.onNodeWithTag(OVERLAY).assertHeightIsEqualTo(hostHeight - imeHeight)

        // Resizing the content by the keyboard again shortens it.
        composeRule.runOnIdle { chromeState.isContentResizedByKeyboard = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - imeHeight)
        composeRule.onNodeWithTag(OVERLAY).assertHeightIsEqualTo(hostHeight - imeHeight)
    }

    @Test
    fun `imePadding with nonzero navigation bar and no ancestor consumption pads only by uncovered keyboard`() {
        assertImePaddingWithNavigationBar(consumeNavInAncestor = false)
    }

    @Test
    fun `imePadding with nonzero navigation bar inside navigationBarsPadding pads only by uncovered keyboard`() {
        assertImePaddingWithNavigationBar(consumeNavInAncestor = true)
    }

    private fun assertImePaddingWithNavigationBar(consumeNavInAncestor: Boolean) {
        val navPx = 48
        val imeMidPx = 120
        val imeTargetPx = 240
        val navDp = with(composeRule.density) { navPx.toDp() }
        val expectedMidPaddingDp = with(composeRule.density) { (imeMidPx - navPx).toDp() }

        composeRule.setContent {
            composeView = LocalView.current
            val rootModifier =
                if (consumeNavInAncestor) {
                    Modifier.fillMaxSize().navigationBarsPadding()
                } else {
                    Modifier.fillMaxSize().padding(bottom = navDp)
                }
            Box(rootModifier) {
                BrowserChromeHost(
                    contentState = webContentState,
                    chromeState = chromeState,
                    modifier = Modifier.fillMaxSize().testTag(HOST),
                    bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                ) {
                    Box(Modifier.fillMaxSize().testTag(CONTENT)) {
                        WebContent(webContentState, store, Target.SelectedTab)
                        Box(Modifier.fillMaxSize().imePadding()) {
                            Box(Modifier.fillMaxSize().testTag(OVERLAY))
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        fun buildInsets(imePx: Int): WindowInsetsCompat =
            buildWindowInsets(navBottomPx = navPx, navVisible = true, imeBottomPx = imePx)

        fun assertOverlayBottomPadding(expected: Dp) {
            val contentBounds = composeRule.onNodeWithTag(CONTENT).getBoundsInRoot()
            val overlayBounds = composeRule.onNodeWithTag(OVERLAY).getBoundsInRoot()
            val actualPadding = contentBounds.bottom - overlayBounds.bottom
            assertEquals(expected.value, actualPadding.value, 0.5f)
        }

        val hiddenInsets = buildInsets(imePx = 0)
        val midInsets = buildInsets(imePx = imeMidPx)
        val targetInsets = buildInsets(imePx = imeTargetPx)

        // Keyboard hidden -> 0 padding.
        composeRule.runOnIdle { ViewCompat.dispatchApplyWindowInsets(composeView, hiddenInsets) }
        composeRule.waitForIdle()
        assertOverlayBottomPadding(0.dp)

        // Animating in (target set, not settled) -> current IME - nav.
        val showAnimation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300L)
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationPrepare(showAnimation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
            composeView.dispatchWindowInsetsAnimationStart(
                showAnimation,
                WindowInsetsAnimation.Bounds(
                    android.graphics.Insets.NONE,
                    android.graphics.Insets.of(0, 0, 0, imeTargetPx),
                ),
            )
            composeView.dispatchWindowInsetsAnimationProgress(midInsets.toWindowInsets()!!, listOf(showAnimation))
        }
        composeRule.waitForIdle()
        assertOverlayBottomPadding(expectedMidPaddingDp)

        // Keyboard settled -> 0 padding.
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationProgress(targetInsets.toWindowInsets()!!, listOf(showAnimation))
            composeView.dispatchWindowInsetsAnimationEnd(showAnimation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
        }
        composeRule.waitForIdle()
        assertOverlayBottomPadding(0.dp)

        // Fixed mode settled -> 0 padding.
        composeRule.runOnIdle { chromeState.scrollLocks.add(ActiveAccessibilityServices) }
        composeRule.waitForIdle()
        assertOverlayBottomPadding(0.dp)

        composeRule.runOnIdle { chromeState.scrollLocks.remove(ActiveAccessibilityServices) }
        composeRule.waitForIdle()

        // Hide path (target 0 while current > 0) -> current IME - nav.
        val hideAnimation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300L)
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationPrepare(hideAnimation)
            ViewCompat.dispatchApplyWindowInsets(composeView, hiddenInsets)
            composeView.dispatchWindowInsetsAnimationStart(
                hideAnimation,
                WindowInsetsAnimation.Bounds(
                    android.graphics.Insets.NONE,
                    android.graphics.Insets.of(0, 0, 0, imeTargetPx),
                ),
            )
            composeView.dispatchWindowInsetsAnimationProgress(midInsets.toWindowInsets()!!, listOf(hideAnimation))
        }
        composeRule.waitForIdle()
        assertOverlayBottomPadding(expectedMidPaddingDp)

        // Keyboard hidden again -> 0 padding.
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationProgress(hiddenInsets.toWindowInsets()!!, listOf(hideAnimation))
            composeView.dispatchWindowInsetsAnimationEnd(hideAnimation)
            ViewCompat.dispatchApplyWindowInsets(composeView, hiddenInsets)
        }
        composeRule.waitForIdle()
        assertOverlayBottomPadding(0.dp)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test
    fun `toggling isVisible to false updates IME padding of a fixed-height content child from 0 to keyboard height`() {
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                Box(Modifier.fillMaxSize()) {
                    WebContent(webContentState, store, Target.SelectedTab)
                    Box(
                        Modifier.fillMaxWidth()
                            .height(100.dp)
                            .testTag(CONTENT)
                            .windowInsetsPadding(
                                ComposeWindowInsets.ime.exclude(ComposeWindowInsets.navigationBarsIgnoringVisibility)
                            )
                    ) {
                        Box(Modifier.fillMaxSize().testTag(OVERLAY))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val imeHeight = 60.dp
        val imePx = px(imeHeight)
        val settledInsets =
            WindowInsetsCompat.Builder().setInsets(ime(), Insets.of(0, 0, 0, imePx)).setVisible(ime(), true).build()
        composeRule.runOnIdle { ViewCompat.dispatchApplyWindowInsets(composeView, settledInsets) }
        composeRule.waitForIdle()

        // Settled keyboard consumed by host -> 0 bottom padding inside fixed-height child.
        composeRule.onNodeWithTag(OVERLAY).assertHeightIsEqualTo(100.dp)

        // Toggle Hidden: host stops removing IME, fixed-height child re-measures and pads by keyboard height.
        composeRule.runOnIdle { chromeState.isVisible = false }
        composeRule.waitForIdle()

        val outerBounds = composeRule.onNodeWithTag(CONTENT).getBoundsInRoot()
        val innerBounds = composeRule.onNodeWithTag(OVERLAY).getBoundsInRoot()
        assertEquals(imeHeight.value, (outerBounds.bottom - innerBounds.bottom).value, 0.5f)
        composeRule.onNodeWithTag(OVERLAY).assertHeightIsEqualTo(100.dp - imeHeight)
    }

    @Test
    fun `multiple bottom sticky bars stack vertically and shorten content by their sum`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomStickyBars = {
                    Box(Modifier.fillMaxWidth().height(50.dp).testTag(BOTTOM_STICKY))
                    Box(Modifier.fillMaxWidth().height(50.dp).testTag(BOTTOM_STICKY_SECOND))
                },
            ) {
                WebContent(
                    webContentState,
                    store,
                    Target.SelectedTab,
                    modifier = Modifier.testTag(CONTENT),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BOTTOM_STICKY).assertTopPositionInRootIsEqualTo(hostHeight - 100.dp)
        composeRule.onNodeWithTag(BOTTOM_STICKY_SECOND).assertTopPositionInRootIsEqualTo(hostHeight - 50.dp)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - 100.dp)
        assertEquals(px(100.dp), chromeState.layoutState.bottomStickyBarsHeightPx)
    }

    @Test
    fun `in RTL a narrow sticky bar blocks touches on its physical right area but not on the physical left`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                BrowserChromeHost(
                    contentState = webContentState,
                    chromeState = chromeState,
                    modifier = Modifier.fillMaxSize().testTag(HOST),
                    topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                    bottomStickyBars = { Box(Modifier.width(100.dp).height(60.dp).testTag(BOTTOM_STICKY)) },
                ) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }
        composeRule.waitForIdle()

        val stickyBounds = composeRule.onNodeWithTag(BOTTOM_STICKY).getBoundsInRoot()
        val stickyCenterY = with(composeRule.density) { (stickyBounds.top + stickyBounds.bottom).toPx() / 2f }
        val barCenterX = with(composeRule.density) { (stickyBounds.left + stickyBounds.right).toPx() / 2f }
        val physicalLeftX = with(composeRule.density) { 20.dp.toPx() }

        composeRule.mainClock.autoAdvance = false

        // Touch starting on the narrow bar at the physical right does not move the bars.
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(barCenterX, stickyCenterY))
            moveBy(Offset(0f, -100f))
            up()
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(0f, chromeState.hiddenFraction, 0f)

        // Touch starting at the physical left (outside the bar) moves the bars.
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(physicalLeftX, stickyCenterY))
            moveBy(Offset(0f, -100f))
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(chromeState.hiddenFraction > 0f)
    }

    @Test
    fun `touch exploration enabled before composition applies Fixed bounds on the first frame`() {
        val accessibilityManager =
            ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.ACCESSIBILITY_SERVICE)
                as AccessibilityManager
        shadowOf(accessibilityManager).setTouchExplorationEnabled(true)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(
                    webContentState,
                    store,
                    Target.SelectedTab,
                    modifier = Modifier.testTag(CONTENT),
                )
            }
        }

        composeRule.onNodeWithTag(TOP_BARS).assertTopPositionInRootIsEqualTo(0.dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - 60.dp)
        composeRule.onNodeWithTag(CONTENT).assertTopPositionInRootIsEqualTo(50.dp)
        composeRule.onNodeWithTag(CONTENT).assertHeightIsEqualTo(hostHeight - 110.dp)
    }

    @Test
    fun `toggling WebContent off and on shows the same view again and its deltas still move the bars`() {
        var showWebContent by mutableStateOf(true)
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp)) },
            ) {
                if (showWebContent) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { showWebContent = false }
        composeRule.waitForIdle()
        assertFalse(engineView.isAttachedToWindow)

        composeRule.runOnIdle { showWebContent = true }
        composeRule.waitForIdle()
        assertTrue(engineView.isAttachedToWindow)

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { engineView.verticalScrollDelta.tryEmit(30f) }
        composeRule.mainClock.advanceTimeByFrame()

        assertTrue(chromeState.hiddenFraction > 0f)
    }

    @Test
    fun `GIVEN a new WebContentState WHEN its view scrolls THEN the bars move`() {
        var activeState by mutableStateOf(webContentState)
        composeRule.setContent {
            BrowserChromeHost(
                contentState = activeState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp)) },
            ) {
                WebContent(activeState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        val secondView = FakeEngineView(testContext)
        composeRule.runOnIdle { activeState = WebContentState(secondView) }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { secondView.verticalScrollDelta.tryEmit(30f) }
        composeRule.mainClock.advanceTimeByFrame()

        assertTrue(chromeState.hiddenFraction > 0f)
    }

    @Test
    fun `GIVEN hideSystemBarsOnScroll is true THEN bars cover status and navigation bar areas whether visible or hidden`() {
        var hideSystemBars by mutableStateOf(true)
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                hideSystemBarsOnScroll = hideSystemBars,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                topStickyBars = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(TOP_STICKY)) },
                bottomStickyBars = { Box(Modifier.fillMaxWidth().height(40.dp).testTag(BOTTOM_STICKY)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }

        // System bars visible.
        composeRule.runOnIdle { dispatchSystemBarsInsets(areVisible = true) }
        assertBarsCoverSystemBarsAreas()

        // System bars hidden: bars still cover their areas so content never resizes.
        composeRule.runOnIdle { dispatchSystemBarsInsets(areVisible = false) }
        assertBarsCoverSystemBarsAreas()

        // hideSystemBarsOnScroll false: bars sit between the system bars.
        composeRule.runOnIdle {
            hideSystemBars = false
            dispatchSystemBarsInsets(areVisible = true)
        }
        composeRule.onNodeWithTag(TOP_BARS).assertTopPositionInRootIsEqualTo(20.dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - 70.dp)
        composeRule.runOnIdle {
            assertEquals(px(50.dp), chromeState.layoutState.topBarsHeightPx)
            assertEquals(0, chromeState.layoutState.topSystemBarHeightPx)
            assertEquals(px(60.dp), chromeState.layoutState.bottomBarsHeightPx)
        }
    }

    private fun assertBarsCoverSystemBarsAreas() {
        composeRule.onNodeWithTag(TOP_BARS).assertTopPositionInRootIsEqualTo(20.dp)
        composeRule.onNodeWithTag(TOP_STICKY).assertTopPositionInRootIsEqualTo(70.dp)
        composeRule.onNodeWithTag(BOTTOM_BARS).assertTopPositionInRootIsEqualTo(hostHeight - 70.dp)
        composeRule.onNodeWithTag(BOTTOM_STICKY).assertTopPositionInRootIsEqualTo(hostHeight - 110.dp)
        composeRule.runOnIdle {
            assertEquals(px(70.dp), chromeState.layoutState.topBarsHeightPx)
            assertEquals(px(20.dp), chromeState.layoutState.topSystemBarHeightPx)
            assertEquals(px(70.dp), chromeState.layoutState.bottomBarsHeightPx)
        }
        assertEquals(px(140.dp), engineView.maxHeightCalls.last())
    }

    private fun dispatchSystemBarsInsets(areVisible: Boolean) {
        val statusBarInsets = Insets.of(0, px(20.dp), 0, 0)
        val navigationBarInsets = Insets.of(0, 0, 0, px(10.dp))
        val insets =
            WindowInsetsCompat.Builder()
                .setInsets(statusBars(), if (areVisible) statusBarInsets else Insets.NONE)
                .setInsetsIgnoringVisibility(statusBars(), statusBarInsets)
                .setInsets(navigationBars(), if (areVisible) navigationBarInsets else Insets.NONE)
                .setInsetsIgnoringVisibility(navigationBars(), navigationBarInsets)
                .setVisible(statusBars(), areVisible)
                .setVisible(navigationBars(), areVisible)
                .build()
        ViewCompat.dispatchApplyWindowInsets(composeView, insets)
    }

    @Test
    fun `snackbar host sits above the bottom sticky bars and follows hiddenFraction`() {
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                bottomStickyBars = { Box(Modifier.fillMaxWidth().height(40.dp).testTag(BOTTOM_STICKY)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                snackbarHost = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }

        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 130.dp)

        composeRule.runOnIdle { chromeState.layoutState.hiddenFraction = 0.5f }
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 100.dp)

        composeRule.runOnIdle { chromeState.layoutState.hiddenFraction = 1f }
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 70.dp)
    }

    @Test
    fun `snackbar host without bottom bars, in Fixed mode, and in Hidden mode`() {
        var showBottomBars by mutableStateOf(false)
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = {
                    if (showBottomBars) {
                        Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS))
                    }
                },
                snackbarHost = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }

        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 30.dp)

        composeRule.runOnIdle { showBottomBars = true }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            chromeState.layoutState.hiddenFraction = 0.6f
            chromeState.scrollLocks.add(ActiveAccessibilityServices)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 90.dp)

        composeRule.runOnIdle { chromeState.isVisible = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 30.dp)
    }

    @Test
    fun `snackbar host is centred horizontally`() {
        var layoutDirection by mutableStateOf(LayoutDirection.Ltr)
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                BrowserChromeHost(
                    contentState = webContentState,
                    chromeState = chromeState,
                    modifier = Modifier.fillMaxSize().testTag(HOST),
                    snackbarHost = { Box(Modifier.width(100.dp).height(30.dp).testTag(SNACKBAR)) },
                ) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }

        val expectedLeft = (hostWidth - 100.dp) / 2
        composeRule.onNodeWithTag(SNACKBAR).assertLeftPositionInRootIsEqualTo(expectedLeft)

        composeRule.runOnIdle { layoutDirection = LayoutDirection.Rtl }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SNACKBAR).assertLeftPositionInRootIsEqualTo(expectedLeft)
    }

    @Test
    fun `snackbar host stays above the keyboard`() {
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomStickyBars = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(BOTTOM_STICKY)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                snackbarHost = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        val imeHeight = 200.dp
        val imePx = px(imeHeight)
        val animation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300L)
        val targetInsets = buildWindowInsets(imeBottomPx = imePx)
        composeRule.runOnIdle {
            composeView.dispatchWindowInsetsAnimationPrepare(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
            composeView.dispatchWindowInsetsAnimationStart(
                animation,
                WindowInsetsAnimation.Bounds(
                    android.graphics.Insets.NONE,
                    android.graphics.Insets.of(0, 0, 0, imePx),
                ),
            )
            composeView.dispatchWindowInsetsAnimationProgress(targetInsets.toWindowInsets()!!, listOf(animation))
            composeView.dispatchWindowInsetsAnimationEnd(animation)
            ViewCompat.dispatchApplyWindowInsets(composeView, targetInsets)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - imeHeight - 90.dp - 30.dp)

        composeRule.runOnIdle { chromeState.isVisible = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - imeHeight - 30.dp)
    }

    @Test
    fun `touch on the snackbar host does not reach FakeEngineView or move the bars`() {
        val margin = 12.dp
        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                snackbarHost = {
                    Box(Modifier.fillMaxWidth().padding(margin)) {
                        Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR))
                    }
                },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        engineView.touchActions.clear()

        val snackbarBounds = composeRule.onNodeWithTag(SNACKBAR).getBoundsInRoot()
        val marginX = with(composeRule.density) { (snackbarBounds.left + snackbarBounds.right).toPx() / 2f }
        val marginY = with(composeRule.density) { (snackbarBounds.top - margin / 2).toPx() }

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(marginX, marginY))
            moveBy(Offset(0f, -150f))
            up()
        }
        composeRule.waitForIdle()

        assertTrue(engineView.touchActions.isEmpty())
        assertEquals(0f, chromeState.hiddenFraction, 0f)

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(centerX, centerY))
            moveBy(Offset(0f, -150f))
            up()
        }
        composeRule.waitForIdle()

        assertTrue(engineView.touchActions.isNotEmpty())
        assertTrue(chromeState.hiddenFraction > 0f)
    }

    @Test
    fun `dismissed snackbar no longer blocks touches`() {
        val hostState = SnackbarHostState()
        lateinit var scope: CoroutineScope
        composeRule.setContent {
            scope = rememberCoroutineScope()
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                snackbarHost = {
                    SnackbarHost(hostState) { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) }
                },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        scope.launch { hostState.showSnackbar("x", duration = SnackbarDuration.Indefinite) }
        composeRule.waitForIdle()

        val snackbarBounds = composeRule.onNodeWithTag(SNACKBAR).getBoundsInRoot()
        val startX = with(composeRule.density) { (snackbarBounds.left + snackbarBounds.right).toPx() / 2f }
        val startY = with(composeRule.density) { (snackbarBounds.top + snackbarBounds.bottom).toPx() / 2f }

        engineView.touchActions.clear()
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(startX, startY))
            moveBy(Offset(0f, -150f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(engineView.touchActions.isEmpty())

        composeRule.runOnIdle { hostState.currentSnackbarData?.dismiss() }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        engineView.touchActions.clear()
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(startX, startY))
            moveBy(Offset(0f, -150f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(engineView.touchActions.isNotEmpty())
        assertTrue(chromeState.hiddenFraction > 0f)
    }

    @Test
    fun `with system bars drawn behind, snackbar host sits above the visible navigation bar`() {
        composeRule.setContent {
            composeView = LocalView.current
            // Suppress SystemBarsAutoHide so Robolectric's InsetsController does not overwrite test-dispatched insets.
            CompositionLocalProvider(LocalActivity provides null) {
                BrowserChromeHost(
                    contentState = webContentState,
                    chromeState = chromeState,
                    hideSystemBarsOnScroll = true,
                    modifier = Modifier.fillMaxSize().testTag(HOST),
                    bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                    snackbarHost = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) },
                ) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }
        composeRule.waitForIdle()

        val navPx = px(48.dp)
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                composeView,
                buildWindowInsets(navBottomPx = navPx, navVisible = true),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 60.dp - 48.dp - 30.dp)

        composeRule.runOnIdle { chromeState.layoutState.hiddenFraction = 1f }
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 48.dp - 30.dp)

        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                composeView,
                buildWindowInsets(navBottomPx = navPx, navVisible = false),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 30.dp)

        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                composeView,
                buildWindowInsets(navBottomPx = navPx, navVisible = true),
            )
            chromeState.isVisible = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 48.dp - 30.dp)
    }

    @Test
    fun `with system bars drawn behind, snackbar host stays above keyboard and navigation bar`() {
        composeRule.setContent {
            composeView = LocalView.current
            // Suppress SystemBarsAutoHide so Robolectric's InsetsController does not overwrite test-dispatched insets.
            CompositionLocalProvider(LocalActivity provides null) {
                BrowserChromeHost(
                    contentState = webContentState,
                    chromeState = chromeState,
                    hideSystemBarsOnScroll = true,
                    modifier = Modifier.fillMaxSize().testTag(HOST),
                    bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                    snackbarHost = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) },
                ) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                composeView,
                buildWindowInsets(navBottomPx = px(48.dp), navVisible = true, imeBottomPx = px(300.dp)),
            )
            chromeState.layoutState.hiddenFraction = 1f
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 300.dp - 30.dp)
    }

    @Test
    fun `without drawing behind system bars, keyboard floor excludes the navigation bar`() {
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                snackbarHost = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                composeView,
                buildWindowInsets(navBottomPx = px(48.dp), navVisible = true, imeBottomPx = px(300.dp)),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 300.dp - 30.dp)

        composeRule.runOnIdle { chromeState.isVisible = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertTopPositionInRootIsEqualTo(hostHeight - 300.dp - 30.dp)
    }

    @Test
    fun `snackbar host is narrowed and clamped by horizontal cutouts`() {
        var narrow by mutableStateOf(false)
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                hideSystemBarsOnScroll = true,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                snackbarHost = {
                    if (narrow) {
                        Box(Modifier.width(100.dp).height(30.dp).testTag(SNACKBAR))
                    } else {
                        Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR))
                    }
                },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(composeView, buildWindowInsets(cutoutLeftPx = px(48.dp)))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertLeftPositionInRootIsEqualTo(48.dp)
        composeRule.onNodeWithTag(SNACKBAR).assertWidthIsEqualTo(hostWidth - 48.dp)

        composeRule.runOnIdle { narrow = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertLeftPositionInRootIsEqualTo((hostWidth - 100.dp) / 2)
    }

    @Test
    fun `in RTL a wide snackbar clamped by a left cutout sits at the cutout and blocks touches`() {
        var snackbarWidth by mutableStateOf(0.dp)
        composeRule.setContent {
            composeView = LocalView.current
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                BrowserChromeHost(
                    contentState = webContentState,
                    chromeState = chromeState,
                    hideSystemBarsOnScroll = true,
                    modifier = Modifier.fillMaxSize().testTag(HOST),
                    topBars = { Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS)) },
                    bottomBars = { Box(Modifier.fillMaxWidth().height(60.dp).testTag(BOTTOM_BARS)) },
                    snackbarHost = { Box(Modifier.width(snackbarWidth).height(30.dp).testTag(SNACKBAR)) },
                ) {
                    WebContent(webContentState, store, Target.SelectedTab)
                }
            }
        }
        composeRule.waitForIdle()

        val wideWidth = hostWidth - 60.dp
        composeRule.runOnIdle {
            snackbarWidth = wideWidth
            ViewCompat.dispatchApplyWindowInsets(composeView, buildWindowInsets(cutoutLeftPx = px(48.dp)))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertLeftPositionInRootIsEqualTo(48.dp)

        val snackbarBounds = composeRule.onNodeWithTag(SNACKBAR).getBoundsInRoot()
        val touchX = with(composeRule.density) { (snackbarBounds.right - 10.dp).toPx() }
        val touchY = with(composeRule.density) { (snackbarBounds.top + snackbarBounds.bottom).toPx() / 2f }
        engineView.touchActions.clear()
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(touchX, touchY))
            moveBy(Offset(0f, -150f))
            up()
        }
        composeRule.waitForIdle()

        assertTrue(engineView.touchActions.isEmpty())
        assertEquals(0f, chromeState.hiddenFraction, 0f)
    }

    @Test
    fun `a wide snackbar is clamped away from a right cutout`() {
        var snackbarWidth by mutableStateOf(0.dp)
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                hideSystemBarsOnScroll = true,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                snackbarHost = { Box(Modifier.width(snackbarWidth).height(30.dp).testTag(SNACKBAR)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        val wideWidth = hostWidth - 60.dp
        composeRule.runOnIdle {
            snackbarWidth = wideWidth
            ViewCompat.dispatchApplyWindowInsets(composeView, buildWindowInsets(cutoutRightPx = px(48.dp)))
        }
        composeRule.waitForIdle()

        val snackbarBounds = composeRule.onNodeWithTag(SNACKBAR).getBoundsInRoot()
        assertEquals((hostWidth - 48.dp).value, snackbarBounds.right.value, 0.5f)
    }

    @Test
    fun `without drawing behind system bars, snackbar host is narrowed by an uncovered horizontal cutout`() {
        composeRule.setContent {
            composeView = LocalView.current
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                hideSystemBarsOnScroll = false,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                snackbarHost = { Box(Modifier.fillMaxWidth().height(30.dp).testTag(SNACKBAR)) },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(composeView, buildWindowInsets(cutoutLeftPx = px(48.dp)))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SNACKBAR).assertLeftPositionInRootIsEqualTo(48.dp)
        composeRule.onNodeWithTag(SNACKBAR).assertWidthIsEqualTo(hostWidth - 48.dp)
    }

    private fun buildWindowInsets(
        navBottomPx: Int = 0,
        navVisible: Boolean = navBottomPx > 0,
        imeBottomPx: Int = 0,
        cutoutLeftPx: Int = 0,
        cutoutRightPx: Int = 0,
    ): WindowInsetsCompat {
        val navInsets = Insets.of(0, 0, 0, navBottomPx)
        val builder =
            WindowInsetsCompat.Builder()
                .setInsets(navigationBars(), if (navVisible) navInsets else Insets.NONE)
                .setInsetsIgnoringVisibility(navigationBars(), navInsets)
                .setVisible(navigationBars(), navVisible)
                .setInsets(ime(), Insets.of(0, 0, 0, imeBottomPx))
                .setVisible(ime(), imeBottomPx > 0)
        if (cutoutLeftPx > 0 || cutoutRightPx > 0) {
            builder.setInsets(displayCutout(), Insets.of(cutoutLeftPx, 0, cutoutRightPx, 0))
        }
        return builder.build()
    }
}

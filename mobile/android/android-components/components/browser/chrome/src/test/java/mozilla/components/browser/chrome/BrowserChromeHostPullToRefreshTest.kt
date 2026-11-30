/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.compose.engine.WebContent
import mozilla.components.compose.engine.WebContentState
import mozilla.components.concept.engine.INPUT_HANDLED
import mozilla.components.concept.engine.INPUT_HANDLED_CONTENT
import mozilla.components.concept.engine.INPUT_UNHANDLED
import mozilla.components.concept.engine.InputResultDetail
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val HOST = "host"
private const val TOP_BARS = "topBars"
private const val CUSTOM_INDICATOR = "customIndicator"
private const val SCROLL_DIRECTION_TOP = 1 shl 0
private const val SCROLL_DIRECTION_BOTTOM = 1 shl 2
private const val OVERSCROLL_VERTICAL = 1 shl 1

private fun overscrollTopResult(): InputResultDetail =
    InputResultDetail.newInstance()
        .copy(
            inputResult = INPUT_HANDLED,
            scrollDirections = SCROLL_DIRECTION_BOTTOM,
            overscrollDirections = OVERSCROLL_VERTICAL,
        )

private fun scrolledDownResult(): InputResultDetail =
    InputResultDetail.newInstance()
        .copy(
            inputResult = INPUT_HANDLED,
            scrollDirections = SCROLL_DIRECTION_TOP or SCROLL_DIRECTION_BOTTOM,
            overscrollDirections = OVERSCROLL_VERTICAL,
        )

private fun overscrollNoneResult(): InputResultDetail =
    InputResultDetail.newInstance()
        .copy(
            inputResult = INPUT_HANDLED,
            scrollDirections = SCROLL_DIRECTION_BOTTOM,
            overscrollDirections = 0,
        )

private fun shortPageOverscrollTopResult(): InputResultDetail =
    InputResultDetail.newInstance()
        .copy(
            inputResult = INPUT_UNHANDLED,
            scrollDirections = 0,
            overscrollDirections = OVERSCROLL_VERTICAL,
        )

private fun websiteHandledOverscrollResult(): InputResultDetail =
    InputResultDetail.newInstance()
        .copy(
            inputResult = INPUT_HANDLED_CONTENT,
            scrollDirections = 0,
            overscrollDirections = OVERSCROLL_VERTICAL,
        )

@RunWith(AndroidJUnit4::class)
class BrowserChromeHostPullToRefreshTest {
    @get:Rule val composeRule = createComposeRule()

    private lateinit var store: BrowserStore
    private lateinit var engineView: FakeEngineView
    private lateinit var webContentState: WebContentState
    private lateinit var chromeState: BrowserChromeState
    private var touchSlop = 0f

    @Before
    fun setup() {
        store = BrowserStore()
        engineView = FakeEngineView(testContext).apply { inputResultDetail = overscrollTopResult() }
        webContentState = WebContentState(engineView)
        chromeState = BrowserChromeState()
    }

    private fun thresholdPx(): Float = with(composeRule.density) { PullToRefreshDefaults.PositionalThreshold.toPx() }

    private fun setHost(
        onRefresh: (() -> Unit)? = {},
        withTopBars: Boolean = false,
        onContentComposed: () -> Unit = {},
        onBottomBarsComposed: () -> Unit = {},
    ) {
        val bottomSlot: @Composable () -> Unit = {
            SideEffect(onBottomBarsComposed)
            Box(Modifier.fillMaxWidth().height(56.dp))
        }
        val contentSlot: @Composable () -> Unit = {
            SideEffect(onContentComposed)
            WebContent(webContentState, store, Target.SelectedTab)
        }
        composeRule.setContent {
            touchSlop = LocalViewConfiguration.current.touchSlop
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                topBars = {
                    if (withTopBars) {
                        Box(Modifier.fillMaxWidth().height(50.dp).testTag(TOP_BARS))
                    }
                },
                bottomBars = bottomSlot,
                onRefresh = onRefresh,
                content = contentSlot,
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `pulling past the threshold triggers refresh`() {
        var refreshCount = 0

        setHost(
            onRefresh = {
                refreshCount++
                chromeState.isRefreshing = true
            }
        )

        val drag = touchSlop + thresholdPx() * 2.5f
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + 10f))
            moveBy(Offset(0f, drag))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, refreshCount)
        assertEquals(1f, chromeState.pullToRefreshState.distanceFraction, 0.05f)
    }

    @Test
    fun `short pull below threshold does not refresh and hides indicator`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        val shortDrag = thresholdPx() * 0.5f
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + shortDrag))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `first move up disqualifies pull for the gesture`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 200f))
            moveBy(Offset(0f, -(touchSlop + 20f)))
            moveBy(Offset(0f, thresholdPx() * 3f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `touch handled by website does not trigger refresh`() {
        engineView.inputResultDetail = websiteHandledOverscrollResult()
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 3f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `pulling before the page answered the touch refreshes once the page lets it overscroll`() {
        engineView.inputResultDetail = unknownResult()
        var refreshCount = 0

        setHost(
            onRefresh = {
                refreshCount++
                chromeState.isRefreshing = true
            }
        )

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + 20f))
        }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)

        engineView.inputResultDetail = shortPageOverscrollTopResult()
        composeRule.onNodeWithTag(HOST).performTouchInput {
            moveBy(Offset(0f, thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, refreshCount)
    }

    @Test
    fun `pulling does not refresh when isPullToRefreshEnabled is false`() {
        var refreshCount = 0
        chromeState.isPullToRefreshEnabled = false

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)

        chromeState.isPullToRefreshEnabled = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 1.5f))
        }
        composeRule.waitForIdle()
        assertTrue(chromeState.pullToRefreshState.distanceFraction > 0f)

        chromeState.isPullToRefreshEnabled = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HOST).performTouchInput {
            moveBy(Offset(0f, thresholdPx() * 1.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `turning pull to refresh off while the finger holds a pull hides the indicator before it lifts`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 1.5f))
        }
        composeRule.waitForIdle()
        assertTrue(chromeState.pullToRefreshState.distanceFraction > 0f)

        chromeState.isPullToRefreshEnabled = false
        composeRule.waitForIdle()
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)

        composeRule.onNodeWithTag(HOST).performTouchInput { up() }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `pulling refreshes only while onRefresh is set`() {
        var refreshCount = 0
        var onRefresh by mutableStateOf<(() -> Unit)?>(null)

        composeRule.setContent {
            touchSlop = LocalViewConfiguration.current.touchSlop
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                bottomBars = { Box(Modifier.fillMaxWidth().height(56.dp)) },
                onRefresh = onRefresh,
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        fun pull() {
            composeRule.onNodeWithTag(HOST).performTouchInput {
                down(Offset(100f, 100f))
                moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
                up()
            }
            composeRule.waitForIdle()
        }

        pull()
        assertEquals(0, refreshCount)

        onRefresh = { refreshCount++ }
        composeRule.waitForIdle()
        pull()
        assertEquals(1, refreshCount)

        onRefresh = null
        composeRule.waitForIdle()
        pull()
        assertEquals(1, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `refreshing without onRefresh shows no indicator`() {
        chromeState.isRefreshing = true

        setHost(onRefresh = null)

        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `no onRefresh means pulling does nothing`() {
        setHost(onRefresh = null)

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `tap or scroll while refreshing keeps the indicator visible`() {
        var refreshCount = 0
        chromeState.isRefreshing = true

        setHost(onRefresh = { refreshCount++ })
        assertEquals(1f, chromeState.pullToRefreshState.distanceFraction, 0.05f)

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1f, chromeState.pullToRefreshState.distanceFraction, 0.05f)

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)
        assertEquals(1f, chromeState.pullToRefreshState.distanceFraction, 0.05f)

        chromeState.isRefreshing = false
        composeRule.waitForIdle()
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `onRefresh without setting isRefreshing hides indicator`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `pulling down then back up to zero and down again does not refresh`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + 80f))
            moveBy(Offset(0f, -120f))
            moveBy(Offset(0f, thresholdPx() * 3f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `cancel and pinch mid-pull hide indicator without refreshing`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(0, Offset(100f, 100f))
            moveBy(0, Offset(0f, touchSlop + thresholdPx() * 2.5f))
            cancel()
        }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(0, Offset(100f, 100f))
            moveBy(0, Offset(0f, touchSlop + thresholdPx() * 2.5f))
            down(1, Offset(200f, 100f))
            up(1)
            up(0)
        }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `fast pull and release in one gesture refreshes`() {
        var refreshCount = 0

        setHost(
            onRefresh = {
                refreshCount++
                chromeState.isRefreshing = true
            }
        )

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f), delayMillis = 0L)
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, refreshCount)
    }

    @Test
    fun `top-bars host reveals the bars without delaying the pull`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ }, withTopBars = true)

        chromeState.layoutState.hiddenFraction = 1f
        composeRule.waitForIdle()

        val halfBarMove = with(composeRule.density) { 25.dp.toPx() }
        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 150f))
            moveBy(Offset(0f, touchSlop + halfBarMove))
        }
        composeRule.waitForIdle()

        assertTrue(chromeState.layoutState.hiddenFraction < 1f)
        assertTrue(chromeState.pullToRefreshState.distanceFraction > 0f)

        composeRule.onNodeWithTag(HOST).performTouchInput {
            moveBy(Offset(0f, thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, refreshCount)
    }

    @Test
    fun `page scrolled down cannot overscroll top and does not refresh`() {
        engineView.inputResultDetail = scrolledDownResult()
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `overscroll behavior none does not refresh`() {
        engineView.inputResultDetail = overscrollNoneResult()
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }

    @Test
    fun `refresh starting mid-pull keeps the indicator at the refreshing position and does not refresh again`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 0.5f))
        }
        composeRule.waitForIdle()
        assertTrue(chromeState.pullToRefreshState.distanceFraction > 0f)

        chromeState.isRefreshing = true
        composeRule.waitForIdle()
        assertEquals(1f, chromeState.pullToRefreshState.distanceFraction, 0.05f)

        composeRule.onNodeWithTag(HOST).performTouchInput { moveBy(Offset(0f, thresholdPx() * 2.5f)) }
        composeRule.waitForIdle()
        assertEquals(1f, chromeState.pullToRefreshState.distanceFraction, 0.05f)

        composeRule.onNodeWithTag(HOST).performTouchInput { up() }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)
        assertEquals(1f, chromeState.pullToRefreshState.distanceFraction, 0.05f)
    }

    @Test
    fun `pulling and setting isRefreshing do not recompose the content or the bottom bars`() {
        var contentCompositions = 0
        var bottomBarsCompositions = 0

        setHost(
            onRefresh = { chromeState.isRefreshing = true },
            onContentComposed = { contentCompositions++ },
            onBottomBarsComposed = { bottomBarsCompositions++ },
        )

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + 10f))
            repeat(5) { moveBy(Offset(0f, thresholdPx() * 0.5f)) }
            up()
        }
        composeRule.waitForIdle()
        assertTrue(chromeState.isRefreshing)

        chromeState.isRefreshing = false
        composeRule.waitForIdle()
        chromeState.isRefreshing = true
        composeRule.waitForIdle()
        chromeState.isRefreshing = false
        composeRule.waitForIdle()

        assertEquals(1, contentCompositions)
        assertEquals(1, bottomBarsCompositions)
    }

    @Test
    fun `a custom pullToRefreshIndicator is composed with the chrome state and only while onRefresh is set`() {
        var receivedState: BrowserChromeState? = null
        var onRefresh by mutableStateOf<(() -> Unit)?>(null)

        composeRule.setContent {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                modifier = Modifier.fillMaxSize().testTag(HOST),
                onRefresh = onRefresh,
                pullToRefreshIndicator = { state ->
                    receivedState = state
                    Box(Modifier.size(10.dp).testTag(CUSTOM_INDICATOR))
                },
            ) {
                WebContent(webContentState, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(CUSTOM_INDICATOR).assertDoesNotExist()

        onRefresh = {}
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(CUSTOM_INDICATOR).assertExists()
        assertSame(chromeState, receivedState)
    }

    @Test
    fun `chrome hidden prevents pull and hiding mid-pull hides indicator without refreshing`() {
        var refreshCount = 0

        setHost(onRefresh = { refreshCount++ })

        chromeState.isVisible = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 2.5f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)

        chromeState.isVisible = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HOST).performTouchInput {
            down(Offset(100f, 100f))
            moveBy(Offset(0f, touchSlop + thresholdPx() * 1.5f))
        }
        composeRule.waitForIdle()
        assertTrue(chromeState.pullToRefreshState.distanceFraction > 0f)

        chromeState.isVisible = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HOST).performTouchInput {
            moveBy(Offset(0f, thresholdPx() * 1.5f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, refreshCount)
        assertEquals(0f, chromeState.pullToRefreshState.distanceFraction, 0.01f)
    }
}

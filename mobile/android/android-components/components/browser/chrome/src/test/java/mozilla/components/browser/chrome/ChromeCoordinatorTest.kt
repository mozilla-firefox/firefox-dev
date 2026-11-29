/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mozilla.components.browser.chrome.BrowserChromeState.ScrollLock.ActiveAccessibilityServices
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val MIN_FLING_VELOCITY = 200f

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ChromeCoordinatorTest {
    private lateinit var state: BrowserChromeState
    private lateinit var engineView: FakeEngineView

    @Before
    fun setup() {
        state =
            BrowserChromeState().apply {
                layoutState.topBarsHeightPx = 100
                layoutState.hiddenFraction = 0.8f
            }
        engineView = FakeEngineView(testContext)
    }

    @Test
    fun `WHEN requested to expand during touch THEN expand after touch release`() =
        runTest(StandardTestDispatcher()) {
            val coordinator = startCoordinator()
            coordinator.onDown()

            state.expand()
            runCurrent()
            advanceTimeBy(500.milliseconds)
            assertEquals(0.8f, state.hiddenFraction, 0f)

            coordinator.onUp(0f, 0f)
            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `WHEN requests change during touch THEN apply the latest request after touch release`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.2f
            val coordinator = startCoordinator()
            coordinator.onDown()

            state.expand()
            runCurrent()
            state.collapse()
            runCurrent()

            coordinator.onUp(0f, 0f)
            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `WHEN flinging THEN follow engine view scroll deltas and snap after scrolling becomes idle`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.2f
            startCoordinator()

            repeat(4) {
                engineView.verticalScrollDelta.emit(10f)
                advanceTimeBy(50.milliseconds)
            }
            assertEquals(0.6f, state.hiddenFraction, 0.0001f)

            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN top bars WHEN touching to scroll THEN ignore engine deltas and follow finger dy`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.2f
            val coordinator = startCoordinator()
            coordinator.onDown()

            engineView.verticalScrollDelta.emit(30f)
            runCurrent()
            assertEquals(0.2f, state.hiddenFraction, 0f)

            coordinator.onFingerDy(30f)
            assertEquals(0.5f, state.hiddenFraction, 0.0001f)
        }

    @Test
    fun `GIVEN no touch WHEN collapsing is requested THEN the bars animate to fully hidden`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0f
            startCoordinator()

            state.collapse()
            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN partly hidden bars WHEN a touch ends less than half way THEN the bars settle fully shown`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.3f
            val coordinator = startCoordinator()
            coordinator.onDown()

            coordinator.onUp(0f, 0f)
            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN partly hidden bars WHEN a touch ends at least half way THEN the bars settle fully hidden`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.5f
            val coordinator = startCoordinator()
            coordinator.onDown()

            coordinator.onUp(0f, 0f)
            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN DynamicShowing WHEN page is flinging THEN bars do not move`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0f
            state.disableScrolling()
            Snapshot.sendApplyNotifications()
            startCoordinator()

            engineView.verticalScrollDelta.emit(30f)
            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN Hidden chrome WHEN page is flinging or touch ends partly hidden THEN bars do not move`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.3f
            state.isVisible = false
            Snapshot.sendApplyNotifications()
            val coordinator = startCoordinator()

            engineView.verticalScrollDelta.emit(30f)
            coordinator.onDown()
            coordinator.onUp(0f, 0f)
            advanceTimeBy(500.milliseconds)
            assertEquals(0.3f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN page cannot scroll in either direction THEN finger dy is ignored`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0f
            engineView.inputResultDetail = handledNotScrollableResult()
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onFingerDy(40f)
            assertEquals(0f, state.hiddenFraction, 0f)

            engineView.inputResultDetail = unhandledResult()
            coordinator.onFingerDy(40f)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN INPUT_HANDLED_CONTENT (selection-handle drag) THEN finger dy and touch deltas are ignored`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0f
            engineView.inputResultDetail = handledContentResult()
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onFingerDy(40f)
            engineView.verticalScrollDelta.emit(40f)
            runCurrent()

            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN bottom-only bars THEN finger dy moves only at edge or canOnlyMoveDynamicToolbar, while page deltas apply during touch`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0f
            engineView.canScrollUp = true
            engineView.canScrollDown = true
            val coordinator = startCoordinator()

            coordinator.onDown()
            // Mid-page: finger dy ignored, page delta applies.
            coordinator.onFingerDy(30f)
            assertEquals(0f, state.hiddenFraction, 0f)

            engineView.verticalScrollDelta.emit(20f)
            runCurrent()
            assertEquals(0.2f, state.hiddenFraction, 0.0001f)

            // At bottom edge: positive dy applies.
            engineView.canScrollDown = false
            coordinator.onFingerDy(30f)
            assertEquals(0.5f, state.hiddenFraction, 0.0001f)

            // At top edge: negative dy applies.
            engineView.canScrollUp = false
            coordinator.onFingerDy(-20f)
            assertEquals(0.3f, state.hiddenFraction, 0.0001f)

            // Mid-page with canOnlyMoveDynamicToolbar: finger dy applies.
            engineView.canScrollUp = true
            engineView.canScrollDown = true
            engineView.inputResultDetail = handledScrollableResult(rootWillNotScroll = true)
            coordinator.onFingerDy(20f)
            assertEquals(0.5f, state.hiddenFraction, 0.0001f)
        }

    @Test
    fun `GIVEN late inputResultDetail arriving at first onFingerDy THEN edge fling collapses`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0f
            engineView.canScrollDown = false
            engineView.inputResultDetail = unknownResult()
            val coordinator = startCoordinator()

            coordinator.onDown()
            engineView.inputResultDetail = handledScrollableResult()
            coordinator.onFingerDy(10f)
            coordinator.onUp(velocityX = 0f, velocityY = -500f)

            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN late inputResultDetail arriving only at onUp THEN edge fling still collapses`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0f
            engineView.canScrollDown = false
            engineView.inputResultDetail = unknownResult()
            val coordinator = startCoordinator()

            coordinator.onDown()
            engineView.inputResultDetail = handledScrollableResult()
            coordinator.onUp(velocityX = 0f, velocityY = -500f)

            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN edge fling to end from hiddenFraction 0f THEN bars collapse`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0f
            engineView.canScrollDown = false
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(velocityX = 0f, velocityY = -500f)

            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN edge fling to start at top edge from hiddenFraction 1f THEN bars expand`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 1f
            engineView.canScrollUp = false
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(velocityX = 0f, velocityY = 500f)

            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN horizontal-dominant fling at edge THEN half rule applies instead of edge fling`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0.2f
            engineView.canScrollDown = false
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(velocityX = 800f, velocityY = -500f)

            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN slow release at edge THEN half rule applies instead of edge fling`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0.2f
            engineView.canScrollDown = false
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(velocityX = 0f, velocityY = -(MIN_FLING_VELOCITY - 10f))

            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN onCancel after movement at edge THEN does not fling and uses half rule`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0.2f
            engineView.canScrollDown = false
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onCancel()

            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN scale gesture THEN onScaleBegin snaps immediately and suppresses movement until onScaleEnd`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.3f
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onScaleBegin()
            assertEquals(0f, state.hiddenFraction, 0f)

            coordinator.onFingerDy(50f)
            engineView.verticalScrollDelta.emit(50f)
            runCurrent()
            assertEquals(0f, state.hiddenFraction, 0f)

            coordinator.onScaleEnd()
            coordinator.onFingerDy(50f)
            assertEquals(0.5f, state.hiddenFraction, 0.0001f)
        }

    @Test
    fun `GIVEN mode switches to Fixed THEN hiddenFraction resets to 0 and running animations stop`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0f
            startCoordinator()

            state.collapse()
            advanceTimeBy(100.milliseconds)
            assertTrue(state.hiddenFraction > 0f)

            state.scrollLocks.add(ActiveAccessibilityServices)
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(0f, state.hiddenFraction, 0f)

            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN disableScrolling during snap delay THEN no snap runs`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.7f
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(0f, 0f)
            advanceTimeBy(50.milliseconds)

            state.disableScrolling()
            Snapshot.sendApplyNotifications()
            advanceTimeBy(500.milliseconds)
            assertEquals(0.7f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN disableScrolling during snap animation THEN snap stops where it is`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.6f
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(0f, 0f)
            advanceTimeBy(150.milliseconds) // past 100ms delay, partway through snap
            val midFraction = state.hiddenFraction
            assertTrue(midFraction > 0.6f && midFraction < 1f)

            state.disableScrolling()
            Snapshot.sendApplyNotifications()
            advanceTimeBy(500.milliseconds)
            assertEquals(midFraction, state.hiddenFraction, 0.0001f)
        }

    @Test
    fun `GIVEN expand then disableScrolling THEN explicit expand animation finishes`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 1f
            startCoordinator()

            state.expand()
            state.disableScrolling()
            Snapshot.sendApplyNotifications()

            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN expand then disableScrolling WHEN enableScrolling after 50ms THEN expand finishes as one tween`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 1f
            startCoordinator()

            state.expand()
            state.disableScrolling()
            Snapshot.sendApplyNotifications()

            advanceTimeBy(48.milliseconds)
            var previous = state.hiddenFraction
            assertTrue(previous < 1f && previous > 0f)

            advanceTimeBy(2.milliseconds)
            state.enableScrolling()
            Snapshot.sendApplyNotifications()

            advanceTimeBy(14.milliseconds) // t = 64ms
            var current = state.hiddenFraction
            assertTrue("Expected fraction to keep decreasing at 64ms", current < previous)
            previous = current

            // Step every 16ms frame through t = 304ms (288ms elapsed since first animation frame at 16ms).
            repeat(15) {
                advanceTimeBy(16.milliseconds)
                runCurrent()
                current = state.hiddenFraction
                assertTrue("Expected strictly decreasing fraction ($current < $previous)", current < previous)
                previous = current
            }
            assertTrue("Expected animation still running just before 300ms", previous > 0f)

            advanceTimeBy(16.milliseconds) // t = 320ms (~300ms from first frame)
            runCurrent()
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN edge fling up at bottom edge WHEN expand within snap delay THEN later scroll delta does not collapse`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.topBarsHeightPx = 0
            state.layoutState.bottomBarsHeightPx = 100
            state.layoutState.hiddenFraction = 0f
            engineView.canScrollDown = false
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(velocityX = 0f, velocityY = -500f)

            advanceTimeBy(50.milliseconds)
            state.expand()
            runCurrent()

            engineView.verticalScrollDelta.emit(10f)
            runCurrent()
            assertEquals(0.1f, state.hiddenFraction, 0.0001f)

            advanceTimeBy(500.milliseconds)
            assertEquals(0f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN disableScrolling during snap animation WHEN enableScrolling is called THEN half rule snaps after delay`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.6f
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(0f, 0f)
            advanceTimeBy(150.milliseconds)
            val midFraction = state.hiddenFraction
            assertTrue(midFraction > 0.6f && midFraction < 1f)

            state.disableScrolling()
            Snapshot.sendApplyNotifications()
            advanceTimeBy(500.milliseconds)
            assertEquals(midFraction, state.hiddenFraction, 0.0001f)

            state.enableScrolling()
            Snapshot.sendApplyNotifications()
            advanceTimeBy(500.milliseconds)
            assertEquals(1f, state.hiddenFraction, 0f)
        }

    @Test
    fun `GIVEN isVisible becomes false during snap animation THEN hiddenFraction stays where it stopped`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.6f
            val coordinator = startCoordinator()

            coordinator.onDown()
            coordinator.onUp(0f, 0f)
            advanceTimeBy(150.milliseconds)
            val midFraction = state.hiddenFraction
            assertTrue(midFraction > 0.6f && midFraction < 1f)

            state.isVisible = false
            Snapshot.sendApplyNotifications()
            advanceTimeBy(500.milliseconds)
            assertEquals(midFraction, state.hiddenFraction, 0.0001f)
        }

    @Test
    fun `WHEN cancel is called THEN running animation and snap jobs stop`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0f
            val coordinator = startCoordinator()

            state.collapse()
            advanceTimeBy(100.milliseconds)
            val midFraction = state.hiddenFraction
            assertTrue(midFraction > 0f && midFraction < 1f)

            coordinator.cancel()
            advanceTimeBy(500.milliseconds)
            assertEquals(midFraction, state.hiddenFraction, 0.0001f)
        }

    @Test
    fun `WHEN cancel is called THEN subsequent gesture callbacks leave hiddenFraction unchanged`() =
        runTest(StandardTestDispatcher()) {
            state.layoutState.hiddenFraction = 0.6f
            val coordinator = startCoordinator()

            coordinator.cancel()
            coordinator.onDown()
            coordinator.onFingerDy(20f)
            coordinator.onCancel()

            advanceTimeBy(500.milliseconds)
            assertEquals(0.6f, state.hiddenFraction, 0f)
        }

    private fun TestScope.startCoordinator(): ChromeCoordinator {
        val frameClock =
            object : MonotonicFrameClock {
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    delay(16.milliseconds)
                    return onFrame(testScheduler.currentTime * 1_000_000)
                }
            }
        val animScope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + frameClock)
        val coordinator =
            ChromeCoordinator(
                scope = animScope,
                state = state,
                engineView = { engineView },
                minFlingVelocity = MIN_FLING_VELOCITY,
            )
        backgroundScope.launch(frameClock) {
            coordinator.run(state.chromeRequests.receiveAsFlow(), engineView.verticalScrollDelta)
        }
        runCurrent()
        return coordinator
    }
}

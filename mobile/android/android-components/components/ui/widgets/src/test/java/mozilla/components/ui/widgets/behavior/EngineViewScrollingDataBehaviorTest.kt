/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.ui.widgets.behavior

import android.content.Context
import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_POINTER_DOWN
import android.view.MotionEvent.ACTION_POINTER_UP
import android.view.MotionEvent.ACTION_UP
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView
import mozilla.components.concept.engine.INPUT_HANDLED
import mozilla.components.concept.engine.INPUT_HANDLED_CONTENT
import mozilla.components.concept.engine.InputResultDetail
import mozilla.components.concept.engine.selection.SelectionActionDelegate
import mozilla.components.support.test.any
import mozilla.components.support.test.mock
import mozilla.components.support.test.robolectric.testContext
import mozilla.components.ui.widgets.behavior.DependencyGravity.Bottom
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions

@RunWith(AndroidJUnit4::class)
class EngineViewScrollingDataBehaviorTest {
    @Test
    fun `GIVEN dependency is not valid WHEN scrolling starts THEN don't do anything`() {
        val dependency: View = mock()
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), dependency, Bottom)
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator

        doReturn(View.GONE).`when`(dependency).visibility
        val acceptsNestedScroll =
            behavior.onStartNestedScroll(
                coordinatorLayout = mock(),
                child = mock(),
                directTargetChild = mock(),
                target = mock(),
                axes = ViewCompat.SCROLL_AXIS_VERTICAL,
                type = ViewCompat.TYPE_TOUCH,
            )

        assertFalse(acceptsNestedScroll)
        verify(yTranslator, never()).cancelInProgressTranslation()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN dependency is valid WHEN scrolling ends THEN snap the dependency`() = runTest {
        val dependency: View = mock()
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), dependency, Bottom, this + Job())
        behavior.enableScrolling()
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator

        doReturn(View.VISIBLE).`when`(dependency).visibility
        behavior.onStartNestedScroll(
            coordinatorLayout = mock(),
            child = mock(),
            directTargetChild = mock(),
            target = mock(),
            axes = ViewCompat.SCROLL_AXIS_VERTICAL,
            type = ViewCompat.TYPE_TOUCH,
        )
        behavior.onStopNestedScroll(
            coordinatorLayout = mock(),
            child = mock(),
            target = mock(),
            type = 0,
        )
        advanceUntilIdle()

        verify(yTranslator).snapWithAnimation(any())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN dependency is not valid WHEN scrolling ends THEN don't to anything`() = runTest {
        val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
        val (behavior, dependency, yTranslator) = createScrollingBehavior(scrollDeltaUpdates)

        behavior.onStartNestedScroll(
            coordinatorLayout = mock(),
            child = mock(),
            directTargetChild = mock(),
            target = mock(),
            axes = ViewCompat.SCROLL_AXIS_VERTICAL,
            type = ViewCompat.TYPE_TOUCH,
        )
        runCurrent()
        doReturn(View.GONE).`when`(dependency).visibility
        behavior.onStopNestedScroll(
            coordinatorLayout = mock(),
            child = mock(),
            target = mock(),
            type = 0,
        )
        scrollDeltaUpdates.emit(10f)
        advanceUntilIdle()

        verify(yTranslator, never()).snapWithAnimation(any())
    }

    @Test
    fun `WHEN called to expand the dependency THEN do this through the y translator`() {
        val dependency: View = mock()
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), dependency, Bottom)
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator

        behavior.forceExpand()

        verify(yTranslator).expandWithAnimation(dependency)
    }

    @Test
    fun `WHEN called to collapse the dependency THEN do this through the y translator`() {
        val dependency: View = mock()
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), dependency, Bottom)
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator

        behavior.forceCollapse()

        verify(yTranslator).collapseWithAnimation(dependency)
    }

    @Test
    fun `WHEN scrolling is enabled THEN remember this internally`() {
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), mock(), Bottom)

        assertFalse(behavior.isScrollEnabled)
        behavior.enableScrolling()

        assertTrue(behavior.isScrollEnabled)
    }

    @Test
    fun `GIVEN scrolling is disabled THEN remember this internally`() {
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), mock(), Bottom)
        behavior.isScrollEnabled = true

        assertTrue(behavior.isScrollEnabled)
        behavior.disableScrolling()

        assertFalse(behavior.isScrollEnabled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN dependency is valid and scrolling is enabled WHEN receiving vertical scroll data THEN translate the dependency`() =
        runTest {
            val scrollDeltaUpdates = MutableStateFlow(0f)
            val engineView =
                object : EngineView by createDummyEngineView() {
                    override val verticalScrollDelta = scrollDeltaUpdates
                }
            val scrollUpdatesJob = Job()
            val dependency: View = mock()
            doReturn(View.VISIBLE).`when`(dependency).isVisible
            val behavior = EngineViewScrollingDataBehavior(engineView, dependency, Bottom, this + scrollUpdatesJob)
            behavior.enableScrolling()
            val yTranslator: ViewYTranslator = mock()
            behavior.yTranslator = yTranslator

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            scrollDeltaUpdates.emit(8f)
            advanceUntilIdle()
            scrollDeltaUpdates.emit(9f)
            advanceUntilIdle()

            verify(yTranslator).cancelInProgressTranslation()
            verify(yTranslator).translate(dependency, 8f)
            verify(yTranslator).translate(dependency, 9f)
            verifyNoMoreInteractions(yTranslator)

            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()
            verify(yTranslator).snapWithAnimation(dependency)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN scrolling is disabled WHEN receiving vertical scroll data THEN don't translate the dependency`() =
        runTest {
            val scrollDeltaUpdates = MutableStateFlow(0f)
            val engineView =
                object : EngineView by createDummyEngineView() {
                    override val verticalScrollDelta = scrollDeltaUpdates
                }
            val dependency: View = mock()
            doReturn(View.VISIBLE).`when`(dependency).isVisible
            val behavior = EngineViewScrollingDataBehavior(engineView, dependency, Bottom, this + Job())
            behavior.disableScrolling()
            val yTranslator: ViewYTranslator = mock()
            behavior.yTranslator = yTranslator

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            scrollDeltaUpdates.emit(8f)
            advanceUntilIdle()
            scrollDeltaUpdates.emit(9f)
            advanceUntilIdle()
            verifyNoMoreInteractions(yTranslator)

            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()
            verify(yTranslator, never()).snapWithAnimation(dependency)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN the page keeps scrolling after the user lifts the finger WHEN receiving vertical scroll data THEN keep translating the dependency and snap it only after scrolling stops`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) = createScrollingBehavior(scrollDeltaUpdates)

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            scrollDeltaUpdates.emit(10f)
            advanceTimeBy(80)
            scrollDeltaUpdates.emit(20f)
            advanceTimeBy(80)

            verify(yTranslator).translate(dependency, 10f)
            verify(yTranslator).translate(dependency, 20f)
            verify(yTranslator, never()).snapWithAnimation(any())

            advanceUntilIdle()
            verify(yTranslator).snapWithAnimation(dependency)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN a snap is pending after the user lifted the finger WHEN the user touches the page again THEN don't snap and keep translating the dependency only once per scroll delta`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) = createScrollingBehavior(scrollDeltaUpdates)

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceTimeBy(50)
            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            advanceTimeBy(200)
            scrollDeltaUpdates.emit(10f)
            runCurrent()

            verify(yTranslator, never()).snapWithAnimation(any())
            verify(yTranslator, times(1)).translate(dependency, 10f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN the page keeps scrolling after the user lifts the finger WHEN forced to collapse the dependency THEN stop translating it and don't snap it`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) = createScrollingBehavior(scrollDeltaUpdates)

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            scrollDeltaUpdates.emit(10f)
            runCurrent()
            behavior.forceCollapse()
            scrollDeltaUpdates.emit(20f)
            advanceUntilIdle()

            verify(yTranslator).translate(dependency, 10f)
            verify(yTranslator).collapseWithAnimation(dependency)
            verify(yTranslator, never()).translate(dependency, 20f)
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN the page keeps scrolling after the user lifts the finger WHEN scrolling gets disabled THEN stop translating the dependency and don't snap it`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) = createScrollingBehavior(scrollDeltaUpdates)

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            scrollDeltaUpdates.emit(10f)
            runCurrent()
            behavior.disableScrolling()
            scrollDeltaUpdates.emit(20f)
            advanceUntilIdle()

            verify(yTranslator).translate(dependency, 10f)
            verify(yTranslator, never()).translate(dependency, 20f)
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN the dependency got hidden while scrolling WHEN the user lifts the finger THEN don't snap it and stop translating it`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) = createScrollingBehavior(scrollDeltaUpdates)

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            doReturn(View.GONE).`when`(dependency).visibility
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()
            scrollDeltaUpdates.emit(10f)
            runCurrent()

            verify(yTranslator, never()).snapWithAnimation(any())
            verify(yTranslator, never()).translate(dependency, 10f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN page at bottom edge and eligible gesture WHEN flinging downward THEN collapse with animation`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            triggerVerticalFling(behavior, startY = 500f, endY = 0f) {
                behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
                runCurrent()
            }
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).collapseWithAnimation(dependency)
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN page at top edge and eligible gesture WHEN flinging upward THEN expand with animation`() = runTest {
        val (behavior, dependency, yTranslator) =
            createEdgeScrollingBehavior(
                canScrollUp = false,
                inputResultDetail =
                    InputResultDetail.newInstance()
                        .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_TOP),
            )

        triggerVerticalFling(behavior, startY = 0f, endY = 500f) {
            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
        }
        behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
        advanceUntilIdle()

        verify(yTranslator).expandWithAnimation(dependency)
        verify(yTranslator, never()).snapWithAnimation(any())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN page can still scroll in movement direction WHEN snapping after fling THEN use half rule snapWithAnimation`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = true,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            triggerVerticalFling(behavior, startY = 500f, endY = 0f) {
                behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
                runCurrent()
            }
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).snapWithAnimation(dependency)
            verify(yTranslator, never()).collapseWithAnimation(any())
            verify(yTranslator, never()).expandWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN ineligible gesture at edge WHEN snapping after fling THEN use snapWithAnimation`() = runTest {
        val (behavior, dependency, yTranslator) =
            createEdgeScrollingBehavior(
                canScrollDown = false,
                inputResultDetail =
                    InputResultDetail.newInstance()
                        .copy(inputResult = INPUT_HANDLED_CONTENT, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
            )

        triggerVerticalFling(behavior, startY = 500f, endY = 0f) {
            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
        }
        behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
        advanceUntilIdle()

        verify(yTranslator).snapWithAnimation(dependency)
        verify(yTranslator, never()).collapseWithAnimation(any())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN pinch scaling starts WHEN receiving deltas or finger scroll THEN snap immediately and block until next ACTION_DOWN`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            triggerScaleBegin(behavior)

            verify(yTranslator).snapImmediately(dependency)

            scrollDeltaUpdates.emit(12f)
            runCurrent()
            behavior.onTouchVerticalScroll(15f)
            verify(yTranslator, never()).translate(dependency, 12f)
            verify(yTranslator, never()).translate(dependency, 15f)

            doReturn(View.GONE).`when`(dependency).visibility
            val downEvent = TestUtils.getMotionEvent(ACTION_DOWN)
            behavior.onInterceptTouchEvent(mock(), mock(), downEvent)
            doReturn(View.VISIBLE).`when`(dependency).visibility

            scrollDeltaUpdates.emit(12f)
            runCurrent()
            behavior.onTouchVerticalScroll(15f)

            verify(yTranslator).translate(dependency, 12f)
            verify(yTranslator).translate(dependency, 15f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN user is dragging at edge WHEN forceExpand or forceCollapse is called THEN stop finger translation`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            behavior.forceExpand()
            behavior.onTouchVerticalScroll(20f)
            verify(yTranslator, never()).translate(dependency, 20f)

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            behavior.forceCollapse()
            behavior.onTouchVerticalScroll(25f)
            verify(yTranslator, never()).translate(dependency, 25f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN touch handled by content at edge WHEN onTouchVerticalScroll is called THEN do nothing`() = runTest {
        val (behavior, dependency, yTranslator) =
            createEdgeScrollingBehavior(
                canScrollDown = false,
                canScrollUp = false,
                inputResultDetail =
                    InputResultDetail.newInstance()
                        .copy(inputResult = INPUT_HANDLED_CONTENT, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
            )

        behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
        behavior.onTouchVerticalScroll(20f)
        behavior.onTouchVerticalScroll(-20f)

        verify(yTranslator, never()).translate(dependency, 20f)
        verify(yTranslator, never()).translate(dependency, -20f)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN page at bottom or top edge WHEN onTouchVerticalScroll is called in edge direction THEN translate dependency`() =
        runTest {
            val (bottomBehavior, bottomDependency, bottomTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    canScrollUp = true,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )
            bottomBehavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            bottomBehavior.onTouchVerticalScroll(18f)
            bottomBehavior.onTouchVerticalScroll(-18f)
            verify(bottomTranslator).translate(bottomDependency, 18f)
            verify(bottomTranslator, never()).translate(bottomDependency, -18f)

            val (topBehavior, topDependency, topTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = true,
                    canScrollUp = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_TOP),
                )
            topBehavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            topBehavior.onTouchVerticalScroll(-14f)
            topBehavior.onTouchVerticalScroll(14f)
            verify(topTranslator).translate(topDependency, -14f)
            verify(topTranslator, never()).translate(topDependency, 14f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN canOnlyMoveDynamicToolbar is true even when page can scroll WHEN onTouchVerticalScroll is called THEN translate for both directions`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = true,
                    canScrollUp = true,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(
                                inputResult = INPUT_HANDLED,
                                scrollDirections = SCROLL_DIRECTIONS_BOTTOM,
                                rootWillNotScroll = true,
                            ),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            behavior.onTouchVerticalScroll(22f)
            behavior.onTouchVerticalScroll(-16f)

            verify(yTranslator).translate(dependency, 22f)
            verify(yTranslator).translate(dependency, -16f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN not touching or scrolling disabled or no vertical scroll directions WHEN onTouchVerticalScroll is called THEN do nothing`() =
        runTest {
            val (notTouchingBehavior, notTouchingDep, notTouchingTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )
            notTouchingBehavior.onTouchVerticalScroll(20f)
            verify(notTouchingTranslator, never()).translate(notTouchingDep, 20f)

            val (disabledBehavior, disabledDep, disabledTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )
            disabledBehavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            disabledBehavior.disableScrolling()
            disabledBehavior.onTouchVerticalScroll(20f)
            verify(disabledTranslator, never()).translate(disabledDep, 20f)

            val (noDirBehavior, noDirDep, noDirTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_NONE),
                )
            noDirBehavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            noDirBehavior.onTouchVerticalScroll(20f)
            verify(noDirTranslator, never()).translate(noDirDep, 20f)
        }

    @Test
    fun `onInterceptTouchEvent returns false and forwards events to detector only when dependency is visible`() {
        val dependency: View = mock()
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), dependency, Bottom)
        val detector: BrowserGestureDetector = mock()
        behavior.gesturesDetector = detector
        val downEvent = TestUtils.getMotionEvent(ACTION_DOWN)

        doReturn(View.GONE).`when`(dependency).visibility
        assertFalse(behavior.onInterceptTouchEvent(mock(), mock(), downEvent))
        verify(detector, never()).handleTouchEvent(downEvent)

        doReturn(View.VISIBLE).`when`(dependency).visibility
        assertFalse(behavior.onInterceptTouchEvent(mock(), mock(), downEvent))
        verify(detector).handleTouchEvent(downEvent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN edge drag at bottom WHEN forceExpand is called before release THEN do not collapse afterwards`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            scrollDeltaUpdates.emit(10f)
            runCurrent()
            behavior.onTouchVerticalScroll(15f)
            behavior.forceExpand()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).expandWithAnimation(dependency)
            verify(yTranslator, never()).collapseWithAnimation(any())
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN edge drag at bottom WHEN disableScrolling and forceExpand are called before release THEN do not collapse or snap`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            scrollDeltaUpdates.emit(10f)
            runCurrent()
            behavior.onTouchVerticalScroll(15f)
            behavior.disableScrolling()
            behavior.forceExpand()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).expandWithAnimation(dependency)
            verify(yTranslator, never()).collapseWithAnimation(any())
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN upward drag at top edge WHEN forceCollapse is called before release THEN do not expand or snap afterwards`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollUp = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_TOP),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            scrollDeltaUpdates.emit(-10f)
            runCurrent()
            behavior.onTouchVerticalScroll(-15f)
            behavior.forceCollapse()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).collapseWithAnimation(dependency)
            verify(yTranslator, never()).expandWithAnimation(any())
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN movement at edge WHEN scale begins and touch ends THEN snap immediately without edge collapse or expand`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onInterceptTouchEvent(mock(), mock(), TestUtils.getMotionEvent(ACTION_DOWN, 0f, 0f))
            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            behavior.onFling(0f, -1000f)
            triggerScaleBeginWithoutDown(behavior)
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).snapImmediately(dependency)
            verify(yTranslator, never()).collapseWithAnimation(any())
            verify(yTranslator, never()).expandWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN short page at both edges WHEN finger-only upward tug then jitter ends THEN use snapWithAnimation`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    canScrollUp = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            behavior.onTouchVerticalScroll(5f)
            behavior.onTouchVerticalScroll(-1f)
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).snapWithAnimation(dependency)
            verify(yTranslator, never()).collapseWithAnimation(any())
            verify(yTranslator, never()).expandWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN short page at both edges WHEN finger upward tug ends with fling THEN collapse with animation`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    canScrollUp = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            behavior.onTouchVerticalScroll(5f)
            behavior.onTouchVerticalScroll(-1f)
            behavior.onFling(0f, -1000f)
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).collapseWithAnimation(dependency)
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN slow drag to bottom edge WHEN delta arrives after onStopNestedScroll without fling THEN use snapWithAnimation`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollDown = false,
                    canScrollUp = true,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            scrollDeltaUpdates.emit(10f)
            runCurrent()
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            scrollDeltaUpdates.emit(5f)
            runCurrent()
            advanceUntilIdle()

            verify(yTranslator).snapWithAnimation(dependency)
            verify(yTranslator, never()).collapseWithAnimation(any())
            verify(yTranslator, never()).expandWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN small-range page WHEN page delta and finger drag reach bottom edge without fling THEN use snapWithAnimation`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollDown = false,
                    canScrollUp = true,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            scrollDeltaUpdates.emit(20f)
            runCurrent()
            behavior.onTouchVerticalScroll(10f)
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).snapWithAnimation(dependency)
            verify(yTranslator, never()).collapseWithAnimation(any())
            verify(yTranslator, never()).expandWithAnimation(any())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN pinch scaling ends WHEN receiving vertical scroll data without new ACTION_DOWN THEN translate dependency`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollDown = true,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            triggerScaleBegin(behavior)

            scrollDeltaUpdates.emit(12f)
            runCurrent()
            verify(yTranslator, never()).translate(dependency, 12f)

            triggerScaleEnd(behavior)
            scrollDeltaUpdates.emit(14f)
            runCurrent()
            verify(yTranslator).translate(dependency, 14f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN pinch is cancelled by ACTION_CANCEL WHEN receiving vertical scroll data THEN translate dependency`() =
        runTest {
            val scrollDeltaUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 10)
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    scrollDeltaUpdates = scrollDeltaUpdates,
                    canScrollDown = true,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            triggerScaleBegin(behavior)

            scrollDeltaUpdates.emit(12f)
            runCurrent()
            verify(yTranslator, never()).translate(dependency, 12f)

            val cancelEvent = MotionEvent.obtain(0L, 30L, ACTION_CANCEL, 0f, 0f, 0)
            behavior.onInterceptTouchEvent(mock(), mock(), cancelEvent)
            scrollDeltaUpdates.emit(14f)
            runCurrent()
            verify(yTranslator).translate(dependency, 14f)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `GIVEN pinch ends while touching WHEN flinging to bottom edge THEN recompute eligibility and collapse`() =
        runTest {
            val (behavior, dependency, yTranslator) =
                createEdgeScrollingBehavior(
                    canScrollDown = false,
                    inputResultDetail =
                        InputResultDetail.newInstance()
                            .copy(inputResult = INPUT_HANDLED, scrollDirections = SCROLL_DIRECTIONS_BOTTOM),
                )

            behavior.onStartNestedScroll(mock(), mock(), mock(), mock(), 2, 2)
            runCurrent()
            triggerScaleBegin(behavior)
            triggerScaleEnd(behavior)
            behavior.onFling(0f, -1000f)
            behavior.onStopNestedScroll(mock(), mock(), mock(), 2)
            advanceUntilIdle()

            verify(yTranslator).collapseWithAnimation(dependency)
            verify(yTranslator, never()).snapWithAnimation(any())
        }

    private fun triggerVerticalFling(
        behavior: EngineViewScrollingDataBehavior,
        startY: Float,
        endY: Float,
        onAfterDown: () -> Unit,
    ) {
        val step = (endY - startY) / 3f
        behavior.onInterceptTouchEvent(mock(), mock(), MotionEvent.obtain(0L, 0L, ACTION_DOWN, 0f, startY, 0))
        onAfterDown()
        behavior.onInterceptTouchEvent(mock(), mock(), MotionEvent.obtain(0L, 10L, ACTION_MOVE, 0f, startY + step, 0))
        behavior.onInterceptTouchEvent(
            mock(),
            mock(),
            MotionEvent.obtain(0L, 20L, ACTION_MOVE, 0f, startY + 2f * step, 0),
        )
        behavior.onInterceptTouchEvent(mock(), mock(), MotionEvent.obtain(0L, 30L, ACTION_UP, 0f, endY, 0))
    }

    private fun triggerScaleBegin(behavior: EngineViewScrollingDataBehavior) {
        val down = TestUtils.getMotionEvent(ACTION_DOWN, 0f, 0f)
        behavior.onInterceptTouchEvent(mock(), mock(), down)
        triggerScaleBeginWithoutDown(behavior)
    }

    private fun triggerScaleBeginWithoutDown(behavior: EngineViewScrollingDataBehavior) {
        val props =
            arrayOf(
                MotionEvent.PointerProperties().apply { id = 0 },
                MotionEvent.PointerProperties().apply { id = 1 },
            )
        val initialCoords =
            arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = 0f
                    y = 0f
                },
                MotionEvent.PointerCoords().apply {
                    x = 100f
                    y = 0f
                },
            )
        val expandedCoords =
            arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = 0f
                    y = 0f
                },
                MotionEvent.PointerCoords().apply {
                    x = 500f
                    y = 0f
                },
            )
        val pointerDown =
            MotionEvent.obtain(
                0L,
                10L,
                ACTION_POINTER_DOWN or (1 shl 8),
                2,
                props,
                initialCoords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                0,
                0,
            )
        val move = MotionEvent.obtain(0L, 20L, ACTION_MOVE, 2, props, expandedCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        behavior.onInterceptTouchEvent(mock(), mock(), pointerDown)
        behavior.onInterceptTouchEvent(mock(), mock(), move)
    }

    private fun triggerScaleEnd(behavior: EngineViewScrollingDataBehavior) {
        val props =
            arrayOf(
                MotionEvent.PointerProperties().apply { id = 0 },
                MotionEvent.PointerProperties().apply { id = 1 },
            )
        val expandedCoords =
            arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = 0f
                    y = 0f
                },
                MotionEvent.PointerCoords().apply {
                    x = 500f
                    y = 0f
                },
            )
        val pointerUp =
            MotionEvent.obtain(
                0L,
                30L,
                ACTION_POINTER_UP or (1 shl 8),
                2,
                props,
                expandedCoords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                0,
                0,
            )
        behavior.onInterceptTouchEvent(mock(), mock(), pointerUp)
    }

    private fun TestScope.createEdgeScrollingBehavior(
        scrollDeltaUpdates: Flow<Float> = flowOf(),
        canScrollDown: Boolean = true,
        canScrollUp: Boolean = true,
        inputResultDetail: InputResultDetail = InputResultDetail.newInstance(),
    ): Triple<EngineViewScrollingDataBehavior, View, ViewYTranslator> {
        val engineView =
            object : EngineView by createDummyEngineView() {
                override val verticalScrollDelta = scrollDeltaUpdates

                override fun canScrollVerticallyDown() = canScrollDown

                override fun canScrollVerticallyUp() = canScrollUp

                override fun getInputResultDetail() = inputResultDetail
            }
        val dependency: View = mock()
        doReturn(View.VISIBLE).`when`(dependency).visibility
        val behavior = EngineViewScrollingDataBehavior(engineView, dependency, Bottom, this + Job())
        behavior.enableScrolling()
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator
        return Triple(behavior, dependency, yTranslator)
    }

    private fun TestScope.createScrollingBehavior(
        scrollDeltaUpdates: Flow<Float>
    ): Triple<EngineViewScrollingDataBehavior, View, ViewYTranslator> {
        val engineView =
            object : EngineView by createDummyEngineView() {
                override val verticalScrollDelta = scrollDeltaUpdates
            }
        val dependency: View = mock()
        doReturn(View.VISIBLE).`when`(dependency).visibility
        val behavior = EngineViewScrollingDataBehavior(engineView, dependency, Bottom, this + Job())
        behavior.enableScrolling()
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator
        return Triple(behavior, dependency, yTranslator)
    }

    private fun createDummyEngineView(): EngineView = DummyEngineView(testContext)

    open class DummyEngineView(context: Context) : FrameLayout(context), EngineView {
        override val verticalScrollPosition = flowOf(0f)
        override val verticalScrollDelta = flowOf(0f)

        override fun setVerticalClipping(clippingHeight: Int) {}

        override fun setDynamicToolbarMaxHeight(height: Int) {}

        override fun setActivityContext(context: Context?) {}

        override fun captureThumbnail(onFinish: (Bitmap?) -> Unit) = Unit

        override fun render(session: EngineSession) {}

        override fun release() {}

        override var selectionActionDelegate: SelectionActionDelegate? = null

        override fun addWindowInsetsListener(
            key: String,
            listener: androidx.core.view.OnApplyWindowInsetsListener?,
        ) {}

        override fun removeWindowInsetsListener(key: String) {}

        override fun asView() = View(context)
    }

    companion object {
        private const val SCROLL_DIRECTIONS_NONE = 0
        private const val SCROLL_DIRECTIONS_TOP = 1 shl 0
        private const val SCROLL_DIRECTIONS_BOTTOM = 1 shl 2
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.ui.widgets.behavior

import android.content.Context
import android.graphics.Bitmap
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
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator

        doReturn(View.VISIBLE).`when`(dependency).visibility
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
        val dependency: View = mock()
        val behavior = EngineViewScrollingDataBehavior(createDummyEngineView(), dependency, Bottom, this + Job())
        val yTranslator: ViewYTranslator = mock()
        behavior.yTranslator = yTranslator

        doReturn(View.GONE).`when`(dependency).visibility
        behavior.onStopNestedScroll(
            coordinatorLayout = mock(),
            child = mock(),
            target = mock(),
            type = 0,
        )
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
            verify(yTranslator).snapWithAnimation(dependency)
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
}

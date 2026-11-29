/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mozilla.components.browser.engine.gecko.GeckoVerticalScrollListener
import mozilla.components.support.test.argumentCaptor
import mozilla.components.support.test.mock
import org.junit.Test
import org.mockito.Mockito.isNull
import org.mockito.Mockito.verify
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ScrollPositionUpdate.SOURCE_OTHER
import org.mozilla.geckoview.GeckoSession.ScrollPositionUpdate.SOURCE_USER_INTERACTION

@ExperimentalCoroutinesApi
class GeckoVerticalScrollListenerTest {
    private val geckoSession: GeckoSession = mock()
    private val delegateCaptor = argumentCaptor<GeckoSession.CompositorScrollDelegate>()

    private val testScheduler = TestCoroutineScheduler()
    val testDispatcher = StandardTestDispatcher(testScheduler)

    @Test
    fun `WHEN there is no scroll data THEN return 0 for scroll and no deltas`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            val deltas = mutableListOf<Float>()
            scrollListener.scrollYDeltas.onEach { deltas.add(it) }.launchIn(backgroundScope)
            runCurrent()

            assertEquals(0f, scrollListener.scrollYPosition.value)
            assertEquals(emptyList<Float>(), deltas)
        }

    @Test
    fun `GIVEN multiple scroll and zoom updates in a GeckoSession WHEN observing them THEN get the scroll values and scroll deltas only if not zooming`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)

            val positions = mutableListOf<Float>()
            val deltas = mutableListOf<Float>()
            scrollListener.scrollYPosition.onEach { positions.add(it) }.launchIn(backgroundScope)
            scrollListener.scrollYDeltas.onEach { deltas.add(it) }.launchIn(backgroundScope)

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(0f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(50f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(120f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(70f, 2f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(160f, 1.2f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(180f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(150f))
            runCurrent()

            assertEquals(listOf(0f, 50f, 120f, 140f, 192f, 180f, 150f), positions)
            assertEquals(listOf(50f, 70f, -30f), deltas)
            assertEquals(150f, scrollListener.scrollYPosition.value)
        }

    @Test
    fun `GIVEN a new GeckoSession WHEN observing it for scroll details THEN resets reset current data and start observing the new session`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            val positions = mutableListOf<Float>()
            scrollListener.scrollYPosition.onEach { positions.add(it) }.launchIn(backgroundScope)

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val initialDelegate = delegateCaptor.value
            initialDelegate.onScrollChanged(geckoSession, buildScrollUpdate(100f))
            runCurrent()
            assertEquals(100f, scrollListener.scrollYPosition.value)

            val otherGeckoSession: GeckoSession = mock()
            scrollListener.observe(otherGeckoSession)
            runCurrent()
            verify(geckoSession).compositorScrollDelegate = isNull()
            verify(otherGeckoSession).compositorScrollDelegate = delegateCaptor.capture()

            val newDelegate = delegateCaptor.value
            newDelegate.onScrollChanged(otherGeckoSession, buildScrollUpdate(200f))
            runCurrent()
            assertEquals(listOf(0f, 100f, 200f), positions)
            assertEquals(200f, scrollListener.scrollYPosition.value)
        }

    @Test
    fun `GIVEN already reporting scroll updates for a GeckoSession WHEN called to release the session THEN stop reporting scroll updates`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            val deltas = mutableListOf<Float>()
            scrollListener.scrollYDeltas.onEach { deltas.add(it) }.launchIn(backgroundScope)

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(100f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(120f))
            runCurrent()
            assertEquals(120f, scrollListener.scrollYPosition.value)
            assertEquals(listOf(20f), deltas)

            scrollListener.release()
            assertEquals(0f, scrollListener.scrollYPosition.value)
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(200f))
            runCurrent()
            assertEquals(0f, scrollListener.scrollYPosition.value)
            assertEquals(listOf(20f), deltas)
        }

    @Test
    fun `GIVEN scroll updates not caused by the user WHEN observing them THEN update the scroll position but report no deltas for them`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            val deltas = mutableListOf<Float>()
            scrollListener.scrollYDeltas.onEach { deltas.add(it) }.launchIn(backgroundScope)

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(0f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(500f, source = SOURCE_OTHER))
            runCurrent()
            assertEquals(500f, scrollListener.scrollYPosition.value)
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(520f))
            runCurrent()

            assertEquals(listOf(20f), deltas)
        }

    @Test
    fun `GIVEN consecutive user scrolls by the same distance WHEN observing them THEN report every delta`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            val deltas = mutableListOf<Float>()
            scrollListener.scrollYDeltas.onEach { deltas.add(it) }.launchIn(backgroundScope)

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(0f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(10f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(20f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(30f))
            runCurrent()

            assertEquals(listOf(10f, 10f, 10f), deltas)
        }

    @Test
    fun `GIVEN a new GeckoSession WHEN observing it THEN report no delta between the scroll positions of the two sessions`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            val deltas = mutableListOf<Float>()
            scrollListener.scrollYDeltas.onEach { deltas.add(it) }.launchIn(backgroundScope)

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val initialDelegate = delegateCaptor.value
            initialDelegate.onScrollChanged(geckoSession, buildScrollUpdate(1000f))
            runCurrent()

            val otherGeckoSession: GeckoSession = mock()
            scrollListener.observe(otherGeckoSession)
            runCurrent()
            verify(otherGeckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val newDelegate = delegateCaptor.value
            newDelegate.onScrollChanged(otherGeckoSession, buildScrollUpdate(0f))
            runCurrent()
            newDelegate.onScrollChanged(otherGeckoSession, buildScrollUpdate(30f))
            runCurrent()

            assertEquals(listOf(30f), deltas)
        }

    @Test
    fun `GIVEN a user scroll was already reported WHEN starting to observe the deltas THEN that older delta is not reported again`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(0f))
            runCurrent()
            delegate.onScrollChanged(geckoSession, buildScrollUpdate(40f))
            runCurrent()

            val deltas = mutableListOf<Float>()
            scrollListener.scrollYDeltas.onEach { deltas.add(it) }.launchIn(backgroundScope)
            runCurrent()

            assertEquals(emptyList<Float>(), deltas)
        }

    @Test
    fun `GIVEN no updates or NaN maxScrollY WHEN checking scroll edge THEN return null as expected`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            assertNull(scrollListener.lastUpdate)
            assertNull(scrollListener.canScrollDown())
            assertNull(scrollListener.canScrollUp())

            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value

            val nanMaxUpdate = buildScrollUpdate(10f)
            delegate.onScrollChanged(geckoSession, nanMaxUpdate)
            assertEquals(nanMaxUpdate, scrollListener.lastUpdate)
            assertNull(scrollListener.canScrollDown())
            assertTrue(scrollListener.canScrollUp()!!)
        }

    @Test
    fun `GIVEN scroll updates with zoom WHEN within 1 screen px of edge THEN canScrollDown and canScrollUp report false`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value

            delegate.onScrollChanged(
                geckoSession,
                buildScrollUpdateWithMax(scrollY = 0.4f, zoom = 2f, maxScrollY = 100f),
            )
            assertFalse(scrollListener.canScrollUp()!!)
            assertTrue(scrollListener.canScrollDown()!!)

            delegate.onScrollChanged(
                geckoSession,
                buildScrollUpdateWithMax(scrollY = 0.5f, zoom = 2f, maxScrollY = 100f),
            )
            assertTrue(scrollListener.canScrollUp()!!)
            assertTrue(scrollListener.canScrollDown()!!)

            delegate.onScrollChanged(
                geckoSession,
                buildScrollUpdateWithMax(scrollY = 99.6f, zoom = 2f, maxScrollY = 100f),
            )
            assertTrue(scrollListener.canScrollUp()!!)
            assertFalse(scrollListener.canScrollDown()!!)

            delegate.onScrollChanged(
                geckoSession,
                buildScrollUpdateWithMax(scrollY = 99.5f, zoom = 2f, maxScrollY = 100f),
            )
            assertTrue(scrollListener.canScrollDown()!!)
        }

    @Test
    fun `GIVEN an observed session with updates WHEN switching session or releasing THEN lastUpdate is cleared`() =
        runTest(testScheduler) {
            val scrollListener = GeckoVerticalScrollListener(testDispatcher)
            scrollListener.observe(geckoSession)
            advanceUntilIdle()
            verify(geckoSession).compositorScrollDelegate = delegateCaptor.capture()
            val delegate = delegateCaptor.value

            delegate.onScrollChanged(geckoSession, buildScrollUpdateWithMax(scrollY = 50f, maxScrollY = 100f))
            assertTrue(scrollListener.canScrollUp()!!)
            assertTrue(scrollListener.canScrollDown()!!)

            val otherSession: GeckoSession = mock()
            scrollListener.observe(otherSession)
            assertNull(scrollListener.lastUpdate)
            assertNull(scrollListener.canScrollUp())
            assertNull(scrollListener.canScrollDown())

            advanceUntilIdle()
            verify(otherSession).compositorScrollDelegate = delegateCaptor.capture()
            val otherDelegate = delegateCaptor.value
            otherDelegate.onScrollChanged(otherSession, buildScrollUpdateWithMax(scrollY = 10f, maxScrollY = 20f))
            assertTrue(scrollListener.canScrollDown()!!)

            scrollListener.release()
            assertNull(scrollListener.lastUpdate)
            assertNull(scrollListener.canScrollUp())
            assertNull(scrollListener.canScrollDown())
        }

    private fun buildScrollUpdateWithMax(
        scrollY: Float,
        zoom: Float = 1f,
        source: Int = SOURCE_USER_INTERACTION,
        maxScrollY: Float,
    ) =
        mock<GeckoSession>()
            .ScrollPositionUpdate(
                0f,
                scrollY,
                zoom,
                source,
                0f,
                maxScrollY,
            )

    private fun buildScrollUpdate(
        scrollY: Float,
        zoom: Float = 1f,
        source: Int = SOURCE_USER_INTERACTION,
    ) =
        mock<GeckoSession>()
            .ScrollPositionUpdate(
                0f,
                scrollY,
                zoom,
                source,
            )
}

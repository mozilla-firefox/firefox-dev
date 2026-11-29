/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import mozilla.components.browser.chrome.utils.ChromeGestureListener
import mozilla.components.browser.chrome.utils.observeChromeGestures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val HOST_TAG = "host"

@RunWith(AndroidJUnit4::class)
class ChromeGesturesTest {
    @get:Rule val composeRule = createComposeRule()

    private class RecordingListener : ChromeGestureListener {
        val events = mutableListOf<String>()
        val fingerDys = mutableListOf<Float>()
        var lastUpVelocityX: Float? = null
        var lastUpVelocityY: Float? = null
        var upCount = 0
        var cancelCount = 0
        var scaleBeginCount = 0
        var scaleEndCount = 0

        override fun onDown() {
            events.add("down")
        }

        override fun onFingerDy(dy: Float) {
            fingerDys.add(dy)
            events.add("dy")
        }

        override fun onScaleBegin() {
            scaleBeginCount++
            events.add("scaleBegin")
        }

        override fun onScaleEnd() {
            scaleEndCount++
            events.add("scaleEnd")
        }

        override fun onUp(velocityX: Float, velocityY: Float) {
            upCount++
            lastUpVelocityX = velocityX
            lastUpVelocityY = velocityY
            events.add("up")
        }

        override fun onCancel() {
            cancelCount++
            events.add("cancel")
        }
    }

    @Test
    fun `one-finger swipe up emits onDown, finger dy summing to distance minus slop, and negative velocityY onUp`() {
        val listener = RecordingListener()
        var touchSlop = 0f

        composeRule.setContent {
            touchSlop = LocalViewConfiguration.current.touchSlop
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        val distance = 200f
        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            swipeUp(startY = 400f, endY = 400f - distance, durationMillis = 100L)
        }

        assertEquals("down", listener.events.first())
        assertEquals("up", listener.events.last())
        assertEquals(distance - touchSlop, listener.fingerDys.sum(), 1f)
        assertTrue((listener.lastUpVelocityY ?: 0f) < 0f)
    }

    @Test
    fun `sub-slop tap emits onDown, no onFingerDy, and onUp with zero velocity`() {
        val listener = RecordingListener()

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(200f, 200f))
            moveBy(Offset(1f, 2f))
            up()
        }

        assertEquals(listOf("down", "up"), listener.events)
        assertTrue(listener.fingerDys.isEmpty())
        assertEquals(0f, listener.lastUpVelocityX!!, 0f)
        assertEquals(0f, listener.lastUpVelocityY!!, 0f)
    }

    @Test
    fun `horizontal swipe emits no onFingerDy and horizontal velocity dominates vertical`() {
        val listener = RecordingListener()

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            swipeLeft(startX = right - 20f, endX = left + 20f, durationMillis = 100L)
        }

        assertTrue(listener.fingerDys.isEmpty())
        assertEquals(1, listener.upCount)
        assertTrue(abs(listener.lastUpVelocityX!!) > abs(listener.lastUpVelocityY!!))
    }

    @Test
    fun `horizontal-locked swipe ending with a fast vertical flick reports zero velocityY`() {
        val listener = RecordingListener()

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(250f, 400f))
            advanceEventTime(16L)
            moveBy(Offset(-100f, 0f))
            advanceEventTime(16L)
            moveBy(Offset(0f, -150f))
            advanceEventTime(16L)
            moveBy(Offset(0f, -150f))
            advanceEventTime(16L)
            up()
        }

        assertTrue(listener.fingerDys.isEmpty())
        assertEquals(1, listener.upCount)
        assertEquals(0f, listener.lastUpVelocityY!!, 0f)
    }

    @Test
    fun `two-finger pinch emits scaleBegin, suppresses dy while two fingers are down, and 2-to-1 handoff resets velocity`() {
        val listener = RecordingListener()
        var touchSlop = 0f

        composeRule.setContent {
            touchSlop = LocalViewConfiguration.current.touchSlop
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        val stepDy = (touchSlop + 6f) / 3f
        var dysDuringPinch = emptyList<Float>()
        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(pointerId = 0, position = Offset(100f, 400f))
            repeat(8) {
                moveBy(pointerId = 0, delta = Offset(0f, 0.25f), delayMillis = 4L)
            }
            down(pointerId = 1, position = Offset(300f, 100f))
            updatePointerTo(pointerId = 0, position = Offset(100f, 250f))
            updatePointerTo(pointerId = 1, position = Offset(300f, 50f))
            move(delayMillis = 2L)
            advanceEventTime(2L)
            // Lift pointer 0 so pointer 1 becomes tracked (large upward position jump between pointers)
            up(pointerId = 0)
            dysDuringPinch = listener.fingerDys.toList()
            repeat(3) {
                moveBy(pointerId = 1, delta = Offset(0f, stepDy), delayMillis = 20L)
            }
            up(pointerId = 1)
        }

        assertTrue(dysDuringPinch.isEmpty())
        assertEquals(1, listener.scaleBeginCount)
        assertEquals(1, listener.scaleEndCount)
        assertTrue(listener.fingerDys.isNotEmpty())
        assertEquals(1, listener.upCount)
        assertTrue(
            "Expected positive downward velocityY, was ${listener.lastUpVelocityY}",
            listener.lastUpVelocityY!! > 0f,
        )
    }

    @Test
    fun `pinch resets horizontal slop lock so subsequent vertical drag emits onFingerDy`() {
        val listener = RecordingListener()

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(pointerId = 0, position = Offset(250f, 400f))
            advanceEventTime(16L)
            moveBy(pointerId = 0, delta = Offset(-100f, 0f))
            advanceEventTime(16L)
            down(pointerId = 1, position = Offset(150f, 300f))
            advanceEventTime(16L)
            up(pointerId = 0)
            advanceEventTime(16L)
            moveBy(pointerId = 1, delta = Offset(0f, -100f))
            advanceEventTime(16L)
            up(pointerId = 1)
        }

        assertEquals(1, listener.scaleBeginCount)
        assertEquals(1, listener.scaleEndCount)
        assertTrue(listener.fingerDys.isNotEmpty())
    }

    @Test
    fun `double-tap-drag triggers quick scale only after drag past slop, emits no dy, and ends scale at lift`() {
        val listener = RecordingListener()

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(200f, 200f))
            advanceEventTime(20L)
            up()
            advanceEventTime(50L)
            down(Offset(205f, 205f))
            advanceEventTime(16L)
        }

        assertEquals(0, listener.scaleBeginCount)

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            moveBy(Offset(0f, -150f))
            advanceEventTime(16L)
            up()
        }

        assertEquals(1, listener.scaleBeginCount)
        assertEquals(1, listener.scaleEndCount)
        assertTrue(listener.fingerDys.isEmpty())
        assertEquals(
            listOf("down", "up", "down", "scaleBegin", "scaleEnd", "up"),
            listener.events,
        )
    }

    @Test
    fun `plain double tap never triggers scaleBegin and does not arm another quick scale`() {
        val listener = RecordingListener()

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(200f, 200f))
            advanceEventTime(20L)
            up()
            advanceEventTime(50L)
            down(Offset(205f, 205f))
            advanceEventTime(20L)
            up()
        }

        assertEquals(0, listener.scaleBeginCount)
        assertEquals(0, listener.scaleEndCount)
        assertTrue(listener.fingerDys.isEmpty())
        assertEquals(0f, listener.lastUpVelocityX!!, 0f)
        assertEquals(0f, listener.lastUpVelocityY!!, 0f)

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            advanceEventTime(50L)
            down(Offset(205f, 205f))
            advanceEventTime(16L)
            moveBy(Offset(0f, -150f))
            advanceEventTime(16L)
            up()
        }

        assertEquals(0, listener.scaleBeginCount)
        assertTrue(listener.fingerDys.isNotEmpty())
    }

    @Test
    fun `tap followed by horizontal swipe with small vertical drift within double-tap timeout does not trigger scaleBegin`() {
        val listener = RecordingListener()
        var touchSlop = 0f

        composeRule.setContent {
            touchSlop = LocalViewConfiguration.current.touchSlop
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(200f, 200f))
            advanceEventTime(20L)
            up()
            advanceEventTime(50L)
            down(Offset(205f, 205f))
            advanceEventTime(16L)
            repeat(5) {
                moveBy(Offset(-30f, touchSlop / 2f))
                advanceEventTime(16L)
            }
            up()
        }

        assertEquals(0, listener.scaleBeginCount)
        assertEquals(0, listener.scaleEndCount)
        assertTrue(listener.fingerDys.isEmpty())
    }

    @Test
    fun `cancelled gesture emits onCancel and no onUp`() {
        val listener = RecordingListener()

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false }))
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(200f, 400f))
            moveBy(Offset(0f, -100f))
            cancel()
        }

        assertEquals(1, listener.cancelCount)
        assertEquals(0, listener.upCount)
    }

    @Test
    fun `down inside ignoreDownAt emits no callbacks for that gesture`() {
        val listener = RecordingListener()
        val ignoredRect = Rect(0f, 0f, 500f, 100f)

        composeRule.setContent {
            Box(
                Modifier.fillMaxSize()
                    .testTag(HOST_TAG)
                    .observeChromeGestures(listener, ignoreDownAt = { it in ignoredRect })
            )
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(100f, 50f))
            moveBy(Offset(0f, 200f))
            up()
        }

        assertTrue(listener.events.isEmpty())
    }

    @Test
    fun `child pointerInput sees every event unconsumed`() {
        val listener = RecordingListener()
        val childEventTypes = mutableListOf<PointerEventType>()
        var anyConsumed = false

        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(HOST_TAG).observeChromeGestures(listener, ignoreDownAt = { false })) {
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                childEventTypes.add(event.type)
                                if (event.changes.any { it.isConsumed }) {
                                    anyConsumed = true
                                }
                            }
                        }
                    }
                )
            }
        }

        composeRule.onNodeWithTag(HOST_TAG).performTouchInput {
            down(Offset(200f, 400f))
            moveBy(Offset(0f, -120f))
            up()
        }

        assertEquals(listOf(PointerEventType.Press, PointerEventType.Move, PointerEventType.Release), childEventTypes)
        assertTrue(!anyConsumed)
    }
}

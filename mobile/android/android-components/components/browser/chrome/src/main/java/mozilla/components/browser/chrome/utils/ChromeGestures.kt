/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign

private const val DOUBLE_TAP_SLOP_DP = 100

/** Callbacks from [observeChromeGestures] in stationary host coordinates; velocities are in px/s. */
internal interface ChromeGestureListener {
    fun onDown()

    fun onFingerDy(dy: Float)

    fun onScaleBegin()

    fun onScaleEnd()

    fun onUp(velocityX: Float, velocityY: Float)

    fun onCancel()
}

/**
 * Passively observes touch gestures in host coordinates without consuming any pointer events.
 *
 * Gestures starting at a position where [ignoreDownAt] returns `true` are ignored until all pointers lift.
 */
internal fun Modifier.observeChromeGestures(
    listener: ChromeGestureListener,
    ignoreDownAt: (Offset) -> Boolean,
): Modifier =
    pointerInput(listener) {
        val observer =
            ChromeGestureObserver(
                listener = listener,
                ignoreDownAt = ignoreDownAt,
                slop = viewConfiguration.touchSlop,
                maxVelocity = viewConfiguration.maximumFlingVelocity,
                doubleTapTimeout = viewConfiguration.doubleTapTimeoutMillis,
                doubleTapSlop = DOUBLE_TAP_SLOP_DP.dp.toPx(),
            )
        awaitPointerEventScope {
            try {
                while (true) {
                    observer.onEvent(awaitPointerEvent(PointerEventPass.Initial))
                }
            } finally {
                observer.onDetach()
            }
        }
    }

private class ChromeGestureObserver(
    private val listener: ChromeGestureListener,
    private val ignoreDownAt: (Offset) -> Boolean,
    private val slop: Float,
    private val maxVelocity: Float,
    private val doubleTapTimeout: Long,
    private val doubleTapSlop: Float,
) {
    private var inGesture = false
    private var ignoringGesture = false
    private var trackedId: PointerId? = null
    private var lastPosition = Offset.Zero
    private var totalDx = 0f
    private var totalDy = 0f
    private var pastSlop = false
    private var lockedHorizontal = false
    private var scaling = false
    private var quickScale = false
    private var quickScaleCandidate = false
    private var hadScale = false
    private val tracker = VelocityTracker()

    private var hasLastUp = false
    private var lastUpTime = 0L
    private var lastUpPosition = Offset.Zero

    fun onEvent(event: PointerEvent) {
        val pressed = event.changes.filter { it.pressed }
        when {
            ignoringGesture -> {
                if (pressed.isEmpty()) ignoringGesture = false
            }
            !inGesture -> handleDown(pressed)
            pressed.isEmpty() -> handleAllUp(event)
            pressed.size > 1 -> handleMultiPointer()
            else -> handleSinglePointer(pressed.first())
        }
    }

    fun onDetach() {
        if (inGesture) {
            inGesture = false
            listener.onCancel()
        }
    }

    private fun handleDown(pressed: List<PointerInputChange>) {
        if (pressed.isEmpty()) return
        val down = pressed.first()
        if (ignoreDownAt(down.position)) {
            ignoringGesture = true
            return
        }

        inGesture = true
        trackedId = down.id
        lastPosition = down.position
        resetSlop()
        scaling = false
        quickScale = false
        quickScaleCandidate = false
        hadScale = false
        tracker.resetTracking()
        tracker.addPointerInputChange(down)
        listener.onDown()

        if (pressed.size > 1) {
            beginPinchScale()
        } else if (isQuickScale(down)) {
            quickScaleCandidate = true
        }
    }

    private fun handleMultiPointer() {
        if (!scaling) {
            beginPinchScale()
        }
    }

    private fun beginPinchScale() {
        scaling = true
        quickScaleCandidate = false
        hadScale = true
        resetSlop()
        tracker.resetTracking()
        listener.onScaleBegin()
    }

    private fun resetSlop() {
        pastSlop = false
        lockedHorizontal = false
        totalDx = 0f
        totalDy = 0f
    }

    private fun handleSinglePointer(current: PointerInputChange) {
        if (scaling && !quickScale) {
            scaling = false
            resetSlop()
            tracker.resetTracking()
            trackedId = current.id
            lastPosition = current.position
            tracker.addPointerInputChange(current)
            listener.onScaleEnd()
            return
        }
        if (scaling) return

        if (current.id != trackedId) {
            trackedId = current.id
            lastPosition = current.position
            tracker.resetTracking()
            tracker.addPointerInputChange(current)
            return
        }

        tracker.addPointerInputChange(current)
        val dx = lastPosition.x - current.position.x
        val dy = lastPosition.y - current.position.y
        lastPosition = current.position
        totalDx += dx
        totalDy += dy

        if (quickScaleCandidate) {
            if (abs(totalDy) > slop && abs(totalDy) >= abs(totalDx)) {
                quickScaleCandidate = false
                scaling = true
                quickScale = true
                hadScale = true
                listener.onScaleBegin()
            } else if (abs(totalDx) > slop && abs(totalDx) > abs(totalDy)) {
                quickScaleCandidate = false
                lockedHorizontal = true
            }
            return
        }

        if (!pastSlop && !lockedHorizontal) {
            checkSlop()
        } else if (pastSlop && dy != 0f && abs(dy) >= abs(dx)) {
            listener.onFingerDy(dy)
        }
    }

    private fun checkSlop() {
        if (abs(totalDy) > slop && abs(totalDy) >= abs(totalDx)) {
            pastSlop = true
            val initialDy = totalDy - sign(totalDy) * slop
            if (initialDy != 0f) {
                listener.onFingerDy(initialDy)
            }
        } else if (abs(totalDx) > slop) {
            lockedHorizontal = true
        }
    }

    private fun handleAllUp(event: PointerEvent) {
        if (event.changes.any { it.isConsumed }) {
            hasLastUp = false
            resetGesture()
            listener.onCancel()
            return
        }

        val trackedUp = event.changes.firstOrNull { it.id == trackedId } ?: event.changes.firstOrNull()
        if (trackedUp != null) {
            tracker.addPointerInputChange(trackedUp)
        }
        val velocity = tracker.calculateVelocity(Velocity(maxVelocity, maxVelocity))
        val wasScaling = scaling
        val reportVelocityX = pastSlop || lockedHorizontal
        val reportVelocityY = pastSlop
        val wasQuickScaleCandidate = quickScaleCandidate

        val isPlainTap = !reportVelocityX && !hadScale && !wasQuickScaleCandidate
        if (isPlainTap && trackedUp != null) {
            hasLastUp = true
            lastUpTime = trackedUp.uptimeMillis
            lastUpPosition = trackedUp.position
        } else {
            hasLastUp = false
        }

        resetGesture()
        if (wasScaling) {
            listener.onScaleEnd()
        }
        listener.onUp(
            velocityX = if (reportVelocityX) velocity.x else 0f,
            velocityY = if (reportVelocityY) velocity.y else 0f,
        )
    }

    private fun resetGesture() {
        inGesture = false
        trackedId = null
        scaling = false
        quickScale = false
        quickScaleCandidate = false
    }

    private fun isQuickScale(down: PointerInputChange): Boolean {
        if (!hasLastUp) return false
        val elapsed = down.uptimeMillis - lastUpTime
        return elapsed in 0..doubleTapTimeout && (down.position - lastUpPosition).getDistance() <= doubleTapSlop
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.snapshotFlow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import mozilla.components.browser.chrome.BrowserChromeState
import mozilla.components.compose.engine.WebContentState

private const val BARS_ANIMATION_DURATION_MS = 300
private const val SNAP_TO_HIDDEN_FRACTION = 0.5f
private val SCROLL_IDLE_TIMEOUT = 100.milliseconds

/**
 * Coordinates bar movement across touch gestures, engine scroll deltas, snapping, mode changes, and explicit
 * expand/collapse requests.
 */
internal class ChromeCoordinator(
    private val scope: CoroutineScope,
    private val state: BrowserChromeState,
    private val webContent: WebContentState,
    private val minFlingVelocity: Float,
    private val extraListener: ChromeGestureListener? = null,
) : ChromeGestureListener {
    private val layoutState: ChromeLayoutState
        get() = state.layoutState

    private var cancelled = false
    private var isTouching = false
    private var isScaling = false
    private var edgeFallbackEligible = false
    private var flingDirection = 0
    private var animationJob: Job? = null
    private var animationIsSnap = false
    private var snapJob: Job? = null
    private var pendingRequest: ChromeRequest? = null

    private val fingerDrivesBars: Boolean
        get() = layoutState.topBarsHeightPx > layoutState.topSystemBarHeightPx

    private val isPartiallyHidden: Boolean
        get() = layoutState.hiddenFraction > 0f && layoutState.hiddenFraction < 1f

    suspend fun run(requests: Flow<ChromeRequest>, scrollDeltas: Flow<Float>) = coroutineScope {
        launch { snapshotFlow { state.mode }.collect(::onModeChanged) }
        launch { requests.collect(::onRequest) }
        scrollDeltas.collect(::onScrollDelta)
    }

    override fun onDown() {
        if (cancelled) return
        isTouching = true
        isScaling = false
        flingDirection = 0
        edgeFallbackEligible = false
        snapJob?.cancel()
        animationJob?.cancel()
        animationIsSnap = false
        extraListener?.onDown()
    }

    override fun onFingerDy(dy: Float) {
        if (cancelled) return
        handleFingerDy(dy)
        extraListener?.onFingerDy(dy)
    }

    private fun handleFingerDy(dy: Float) {
        if (!isTouching || isScaling || state.mode != ChromeMode.Dynamic) return
        latchEligibility()
        val inputResult = webContent.getInputResultDetail()
        if (!inputResult.canScrollToBottom() && !inputResult.canScrollToTop()) return
        if (fingerDrivesBars || isAtVerticalEdgeInDirection(dy)) {
            layoutState.scrollBy(dy)
        }
    }

    internal fun onScrollDelta(delta: Float) {
        if (cancelled) return
        if (delta == 0f || state.mode != ChromeMode.Dynamic || isScaling) return
        latchEligibility()
        if (isTouching && fingerDrivesBars) return
        if (isTouching && !webContent.getInputResultDetail().isTouchHandledByBrowser()) return
        animationJob?.cancel()
        animationIsSnap = false
        layoutState.scrollBy(delta)
        if (!isTouching) {
            scheduleSnap()
        }
    }

    override fun onScaleBegin() {
        if (cancelled) return
        isScaling = true
        flingDirection = 0
        edgeFallbackEligible = false
        if (state.mode == ChromeMode.Dynamic && isPartiallyHidden) {
            layoutState.hiddenFraction = if (layoutState.hiddenFraction < SNAP_TO_HIDDEN_FRACTION) 0f else 1f
        }
        extraListener?.onScaleBegin()
    }

    override fun onScaleEnd() {
        if (cancelled) return
        isScaling = false
        extraListener?.onScaleEnd()
    }

    override fun onUp(velocityX: Float, velocityY: Float) {
        if (cancelled) return
        latchEligibility()
        if (abs(velocityY) >= minFlingVelocity && abs(velocityY) >= abs(velocityX)) {
            flingDirection = if (velocityY < 0f) 1 else -1
        }
        release()
        extraListener?.onUp(velocityX, velocityY)
    }

    override fun onCancel() {
        if (cancelled) return
        flingDirection = 0
        release()
        extraListener?.onCancel()
    }

    fun cancel() {
        cancelled = true
        animationJob?.cancel()
        animationIsSnap = false
        snapJob?.cancel()
        isTouching = false
        isScaling = false
        flingDirection = 0
        edgeFallbackEligible = false
    }

    private fun release() {
        isTouching = false
        isScaling = false
        snapJob?.cancel()
        animationJob?.cancel()
        animationIsSnap = false
        pendingRequest?.let { animateBars(it, isSnap = false) } ?: scheduleSnap()
    }

    private fun onRequest(request: ChromeRequest) {
        if (cancelled || state.mode == ChromeMode.Fixed) return
        pendingRequest = request
        flingDirection = 0
        edgeFallbackEligible = false
        snapJob?.cancel()
        if (isTouching) {
            animationJob?.cancel()
            animationIsSnap = false
        } else {
            animateBars(request, isSnap = false)
        }
    }

    private fun onModeChanged(mode: ChromeMode) {
        if (cancelled) return
        when (mode) {
            ChromeMode.Fixed -> {
                snapJob?.cancel()
                animationJob?.cancel()
                animationIsSnap = false
                pendingRequest = null
                flingDirection = 0
                edgeFallbackEligible = false
                layoutState.hiddenFraction = 0f
            }
            ChromeMode.DynamicShowing,
            ChromeMode.Hidden -> {
                snapJob?.cancel()
                flingDirection = 0
                edgeFallbackEligible = false
                if (animationIsSnap) {
                    animationJob?.cancel()
                    animationIsSnap = false
                }
            }
            ChromeMode.Dynamic -> {
                if (!isTouching && isPartiallyHidden && animationJob?.isActive != true) {
                    scheduleSnap()
                }
            }
        }
    }

    private fun animateBars(request: ChromeRequest, isSnap: Boolean) {
        if (cancelled) return
        animationJob?.cancel()
        val current = layoutState.hiddenFraction
        val target = if (request == ChromeRequest.EXPAND) 0f else 1f
        if (current == target) {
            if (!isSnap) pendingRequest = null
            animationIsSnap = false
            return
        }
        animationIsSnap = isSnap
        animationJob = scope.launch {
            val durationMs = (BARS_ANIMATION_DURATION_MS * abs(target - current)).roundToInt()
            animate(current, target, animationSpec = tween(durationMs)) { value, _ ->
                layoutState.hiddenFraction = value
            }
            if (!isSnap) pendingRequest = null
            animationIsSnap = false
        }
    }

    private fun scheduleSnap() {
        if (cancelled) return
        snapJob?.cancel()
        snapJob = scope.launch {
            delay(SCROLL_IDLE_TIMEOUT)
            if (cancelled || isTouching) return@launch

            val request = pendingRequest
            if (request != null) {
                animateBars(request, isSnap = false)
            } else if (state.mode == ChromeMode.Dynamic) {
                computeSnapRequest()?.let { animateBars(it, isSnap = true) }
            }
            flingDirection = 0
        }
    }

    private fun computeSnapRequest(): ChromeRequest? =
        when {
            edgeFallbackEligible && flingDirection > 0 && !webContent.canScrollVerticallyDown() ->
                ChromeRequest.COLLAPSE
            edgeFallbackEligible && flingDirection < 0 && !webContent.canScrollVerticallyUp() -> ChromeRequest.EXPAND
            isPartiallyHidden ->
                if (layoutState.hiddenFraction < SNAP_TO_HIDDEN_FRACTION) {
                    ChromeRequest.EXPAND
                } else {
                    ChromeRequest.COLLAPSE
                }
            else -> null
        }

    private fun latchEligibility() {
        if (isTouching && !isScaling && !edgeFallbackEligible) {
            edgeFallbackEligible = isEdgeFallbackEligible()
        }
    }

    private fun isEdgeFallbackEligible(): Boolean =
        !isScaling && webContent.getInputResultDetail().let { it.canScrollToBottom() || it.canScrollToTop() }

    private fun isAtVerticalEdgeInDirection(dy: Float): Boolean =
        (dy > 0f && !webContent.canScrollVerticallyDown()) || (dy < 0f && !webContent.canScrollVerticallyUp())
}

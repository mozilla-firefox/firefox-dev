/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

import androidx.compose.material3.pulltorefresh.PullToRefreshState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import mozilla.components.compose.engine.WebContentState

private const val DRAG_MULTIPLIER = 0.5f
private const val MAX_OVERSHOOT_FRACTION = 2f
private const val TENSION_QUADRATIC_DIVISOR = 4f

/**
 * Translates passive gesture callbacks from [ChromeCoordinator] into [PullToRefreshState] updates and refresh triggers.
 */
internal class PullToRefreshGestures(
    private val scope: CoroutineScope,
    private val state: PullToRefreshState,
    private val webContent: WebContentState,
    private val thresholdPx: Float,
    private val isRefreshing: () -> Boolean,
    private val enabled: () -> Boolean,
    private val onRefresh: () -> Unit,
    private val isChromeHidden: () -> Boolean,
) : ChromeGestureListener {
    private var eligible: Boolean? = null
    private var pulled = 0f
    private var job: Job? = null

    fun isAllowed(): Boolean = enabled() && !isChromeHidden() && !isRefreshing()

    override fun onDown() {
        eligible = null
        pulled = 0f
    }

    override fun onFingerDy(dy: Float) {
        if (!isAllowed()) {
            cancelActivePull()
            return
        }

        if (eligible == null) {
            eligible = resolveEligibility(dy) ?: return
        }

        if (eligible == true) {
            pulled = (pulled - dy * DRAG_MULTIPLIER).coerceAtLeast(0f)
            if (pulled == 0f && dy > 0f) {
                animateToHidden()
                eligible = false
            } else {
                snapTo(tensionFraction(pulled, thresholdPx))
            }
        }
    }

    private fun resolveEligibility(dy: Float): Boolean? {
        if (dy > 0f) return false
        val inputResult = webContent.getInputResultDetail()
        if (inputResult.isTouchHandlingUnknown()) return null
        return !isRefreshing() && inputResult.canOverscrollTop() && !inputResult.isTouchHandledByWebsite()
    }

    override fun onUp(velocityX: Float, velocityY: Float) {
        if (eligible != true) return
        if (pulled >= thresholdPx && isAllowed() && !isRefreshing()) {
            onRefresh()
        }
        if (!isRefreshing()) {
            animateToHidden()
        }
        eligible = false
    }

    override fun onCancel() {
        cancelActivePull()
    }

    override fun onScaleBegin() {
        cancelActivePull()
    }

    override fun onScaleEnd() = Unit

    fun cancel() {
        job?.cancel()
        job = null
        eligible = false
        pulled = 0f
    }

    internal fun cancelActivePull() {
        if (eligible == true && !isRefreshing()) {
            animateToHidden()
        }
        eligible = false
    }

    private fun snapTo(fraction: Float) {
        job?.cancel()
        job = scope.launch { state.snapTo(fraction) }
    }

    private fun animateToHidden() {
        job?.cancel()
        job = scope.launch { state.animateToHidden() }
    }
}

private fun tensionFraction(pulled: Float, thresholdPx: Float): Float {
    if (thresholdPx <= 0f) return 0f
    val progress = pulled / thresholdPx
    if (progress <= 1f) return progress
    val linearTension = (progress - 1f).coerceIn(0f, MAX_OVERSHOOT_FRACTION)
    val tensionPercent = linearTension - (linearTension * linearTension) / TENSION_QUADRATIC_DIVISOR
    return 1f + tensionPercent
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.ui.widgets.behavior

import android.view.MotionEvent
import android.view.View
import androidx.annotation.VisibleForTesting
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.isVisible
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import mozilla.components.concept.base.crash.CrashReporting
import mozilla.components.concept.engine.EngineView
import mozilla.components.support.ktx.android.view.toScope

/**
 * A [CoordinatorLayout.Behavior] implementation to be used for moving [dependency] up/down depending on scroll data
 * exposed by [engineView].
 *
 * This is safe to use even if [dependency] has it's visibility modified.
 *
 * This implementation will:
 * - Show/Hide the [View] automatically when scrolling vertically.
 * - Snap the [View] to be hidden or visible when the user stops scrolling.
 */
class EngineViewScrollingDataBehavior(
    private val engineView: EngineView,
    private val dependency: View,
    dependencyGravity: DependencyGravity,
    private val scrollListenerScope: CoroutineScope = engineView.asView().toScope(),
    crashReporting: CrashReporting? = null,
) : EngineViewScrollingBehavior(engineView, dependency, dependencyGravity) {
    private var scrollUpdatesJob: Job? = null
    private var snapJob: Job? = null
    private var isTouching = false
    private var isScaling = false
    private var edgeFallbackEligible = false
    private var flingDirection = 0

    @VisibleForTesting
    internal var gesturesDetector =
        BrowserGestureDetector(
            engineView.asView().context,
            BrowserGestureDetector.GesturesListener(
                onVerticalScroll = ::onTouchVerticalScroll,
                onScaleBegin = {
                    isScaling = true
                    resetEdgeSnapState()
                    yTranslator.snapImmediately(dependency)
                },
                onScaleEnd = {
                    isScaling = false
                    if (isTouching) {
                        edgeFallbackEligible = isEdgeFallbackEligible()
                    }
                },
                onFling = ::onFling,
            ),
            crashReporting = crashReporting,
        )

    override fun onStartNestedScroll(
        coordinatorLayout: CoordinatorLayout,
        child: View,
        directTargetChild: View,
        target: View,
        axes: Int,
        type: Int,
    ): Boolean {
        if (!dependency.isVisible || !isScrollEnabled) {
            stopScrollUpdates()
            return false
        }

        isTouching = true
        flingDirection = 0
        edgeFallbackEligible = !isScaling && isEdgeFallbackEligible()
        snapJob?.cancel()
        yTranslator.cancelInProgressTranslation()

        if (scrollUpdatesJob?.isActive != true) {
            scrollUpdatesJob = scrollListenerScope.launch {
                engineView.verticalScrollDelta.collect { delta ->
                    if (isActive) {
                        handleScrollDelta(delta)
                    }
                }
            }
        }
        return true
    }

    private fun handleScrollDelta(delta: Float) {
        if (!isScrollEnabled || isScaling) {
            return
        }
        yTranslator.translate(dependency, delta)
        if (!isTouching) {
            scheduleSnap()
        }
    }

    override fun onStopNestedScroll(
        coordinatorLayout: CoordinatorLayout,
        child: View,
        target: View,
        type: Int,
    ) {
        val wasTouching = isTouching
        isTouching = false
        if (wasTouching) {
            scheduleSnap()
        }
    }

    override fun onInterceptTouchEvent(
        parent: CoordinatorLayout,
        child: View,
        ev: MotionEvent,
    ): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            isScaling = false
            flingDirection = 0
        }
        if (dependency.isVisible) {
            gesturesDetector.handleTouchEvent(ev)
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            isScaling = false
        }
        return false
    }

    @VisibleForTesting
    internal fun onFling(velocityX: Float, velocityY: Float) {
        if (velocityY != 0f && abs(velocityY) >= abs(velocityX)) {
            flingDirection = if (velocityY < 0f) 1 else -1
        }
    }

    @VisibleForTesting
    internal fun onTouchVerticalScroll(distance: Float) {
        if (!isTouching || !isScrollEnabled) {
            return
        }
        if (isScaling || !dependency.isVisible) {
            return
        }
        val inputResult = engineView.getInputResultDetail()
        if (!inputResult.canScrollToBottom() && !inputResult.canScrollToTop()) {
            return
        }
        if (isAtVerticalEdgeInDirection(distance) || inputResult.canOnlyMoveDynamicToolbar()) {
            yTranslator.translate(dependency, distance)
        }
    }

    private fun isEdgeFallbackEligible(): Boolean =
        engineView.getInputResultDetail().let { it.canScrollToBottom() || it.canScrollToTop() }

    private fun isAtVerticalEdgeInDirection(distance: Float): Boolean =
        (distance > 0f && !engineView.canScrollVerticallyDown()) ||
            (distance < 0f && !engineView.canScrollVerticallyUp())

    private fun resetEdgeSnapState() {
        edgeFallbackEligible = false
        flingDirection = 0
    }

    override fun forceExpand() {
        stopScrollUpdates()
        super.forceExpand()
    }

    override fun forceCollapse() {
        stopScrollUpdates()
        super.forceCollapse()
    }

    override fun disableScrolling() {
        stopScrollUpdates()
        super.disableScrolling()
    }

    private fun scheduleSnap() {
        snapJob?.cancel()
        snapJob = scrollListenerScope.launch {
            delay(SCROLL_IDLE_TIMEOUT_MS.milliseconds)
            if (dependency.isVisible && isScrollEnabled) {
                snapDependency()
            }
            scrollUpdatesJob?.cancel()
            scrollUpdatesJob = null
        }
    }

    private fun snapDependency() {
        when {
            edgeFallbackEligible && flingDirection > 0 && !engineView.canScrollVerticallyDown() ->
                yTranslator.collapseWithAnimation(dependency)
            edgeFallbackEligible && flingDirection < 0 && !engineView.canScrollVerticallyUp() ->
                yTranslator.expandWithAnimation(dependency)
            else -> yTranslator.snapWithAnimation(dependency)
        }
    }

    private fun stopScrollUpdates() {
        isTouching = false
        isScaling = false
        resetEdgeSnapState()
        snapJob?.cancel()
        snapJob = null
        scrollUpdatesJob?.cancel()
        scrollUpdatesJob = null
    }

    companion object {
        private const val SCROLL_IDLE_TIMEOUT_MS = 100L
    }
}

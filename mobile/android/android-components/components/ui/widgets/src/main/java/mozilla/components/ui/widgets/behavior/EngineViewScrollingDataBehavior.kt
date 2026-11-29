/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.ui.widgets.behavior

import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.isVisible
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
) : EngineViewScrollingBehavior(engineView, dependency, dependencyGravity) {
    private var scrollUpdatesJob: Job? = null
    private var snapJob: Job? = null
    private var isTouching = false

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
        snapJob?.cancel()
        yTranslator.cancelInProgressTranslation()

        if (scrollUpdatesJob?.isActive != true) {
            scrollUpdatesJob = scrollListenerScope.launch {
                engineView.verticalScrollDelta.collect { delta ->
                    if (isActive && isScrollEnabled) {
                        yTranslator.translate(dependency, delta)
                        if (!isTouching) {
                            scheduleSnap()
                        }
                    }
                }
            }
        }
        return true
    }

    override fun onStopNestedScroll(
        coordinatorLayout: CoordinatorLayout,
        child: View,
        target: View,
        type: Int,
    ) {
        isTouching = false
        scheduleSnap()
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
            if (dependency.isVisible) {
                yTranslator.snapWithAnimation(dependency)
            }
            scrollUpdatesJob?.cancel()
            scrollUpdatesJob = null
        }
    }

    private fun stopScrollUpdates() {
        snapJob?.cancel()
        snapJob = null
        scrollUpdatesJob?.cancel()
        scrollUpdatesJob = null
    }

    companion object {
        private const val SCROLL_IDLE_TIMEOUT_MS = 100L
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import kotlin.math.abs
import mozilla.components.concept.engine.EngineView

private const val ALMOST_HIDDEN_TOLERANCE_PX = 2

/**
 * Synchronizes an [EngineView]'s dynamic toolbar max height and vertical clipping with [ChromeLayoutState] during the
 * layout placement phase.
 *
 * Deduplicates [EngineView.setDynamicToolbarMaxHeight] and [EngineView.setVerticalClipping] so the engine is only
 * notified when values change, while re-applying vertical clipping whenever max height changes (which resets clipping
 * to `0` internally) or whenever the [EngineView] instance changes.
 */
internal class EngineViewSync {
    private var lastEngineView: EngineView? = null
    private var lastMaxHeight = -1
    private var lastClipping = 0

    fun sync(engineView: EngineView?, mode: ChromeMode, layoutState: ChromeLayoutState) {
        if (engineView !== lastEngineView) {
            lastEngineView = engineView
            lastMaxHeight = -1
            lastClipping = 0
        }
        if (engineView == null) return

        val isDynamic = mode.isDynamic
        syncEngineView(
            engineView = engineView,
            maxHeight = if (isDynamic) layoutState.computeDynamicBarsMaxHeight() else 0,
            clipping = if (isDynamic) layoutState.computeVerticalClipping() else 0,
        )
    }

    private fun syncEngineView(engineView: EngineView, maxHeight: Int, clipping: Int) {
        if (maxHeight != lastMaxHeight) {
            lastMaxHeight = maxHeight
            lastClipping = 0 // GeckoView resets vertical clipping when max height changes
            engineView.setDynamicToolbarMaxHeight(maxHeight)
        }
        if (clipping != lastClipping) {
            lastClipping = clipping
            engineView.setVerticalClipping(clipping)
        }
    }
}

private fun ChromeLayoutState.computeDynamicBarsMaxHeight() = topBarsHeightPx + bottomBarsHeightPx

private fun ChromeLayoutState.computeVerticalClipping(): Int {
    val maxHeight = topBarsHeightPx + bottomBarsHeightPx
    val contentBottomClipping = topBarsOffsetPx - bottomBarsOffsetPx
    return when {
        // Consider toolbars almost fully hidden as fully hidden. See bug 2005988.
        abs(maxHeight + contentBottomClipping) in 0..ALMOST_HIDDEN_TOLERANCE_PX -> -maxHeight
        else -> contentBottomClipping
    }
}

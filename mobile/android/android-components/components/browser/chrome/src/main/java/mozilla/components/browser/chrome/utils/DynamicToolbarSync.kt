/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

import kotlin.math.abs
import mozilla.components.compose.engine.WebContentState

/**
 * Pixels the bars can still show while reported to the engine as fully hidden: GeckoView treats a clipping even 1px
 * short of the max height as a shown toolbar (bug 2005988), and each bar stack rounds its offset separately.
 */
private const val ALMOST_HIDDEN_TOLERANCE_PX = 2

/** Tells the web content the dynamic toolbar max height and vertical clipping for [mode] and [layoutState]. */
internal fun WebContentState.syncDynamicToolbar(mode: ChromeMode, layoutState: ChromeLayoutState) {
    val isDynamic = mode.isDynamic
    setDynamicToolbarMaxHeight(if (isDynamic) layoutState.computeDynamicBarsMaxHeight() else 0)
    setVerticalClipping(if (isDynamic) layoutState.computeVerticalClipping() else 0)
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

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/**
 * Observable heights and scroll position of the browser chrome: the top and bottom dynamic bars and the sticky bars
 * anchored to them. Only the dynamic bars count towards the dynamic toolbar height and the engine view translation,
 * while the sticky bars shorten the engine view.
 *
 * Not a data class to avoid the churn from creating new instances on every scroll update and following recompositions
 * of every scope reading it if just one property changes.
 */
@Stable
internal class ChromeLayoutState {
    /** Combined measured height of the top bars in pixels, excluding sticky bars. */
    var topBarsHeightPx by mutableIntStateOf(0)

    /** Combined measured height of the bottom bars in pixels, excluding sticky bars. */
    var bottomBarsHeightPx by mutableIntStateOf(0)

    /** Height of the status bar area drawn at the top of the top bars, in pixels. Part of [topBarsHeightPx]. */
    var topSystemBarHeightPx by mutableIntStateOf(0)

    /** Combined measured height of the sticky bars anchored to the bottom of top bars, in pixels. */
    var topStickyBarsHeightPx by mutableIntStateOf(0)

    /** Combined measured height of the sticky bars anchored to the top of bottom bars, in pixels. */
    var bottomStickyBarsHeightPx by mutableIntStateOf(0)

    /**
     * Fraction of the bars scrolled off screen: 0f is fully shown and 1f is fully hidden. Each bar stack translates by
     * this fraction of its own height so that bars of different heights finish showing or hiding at the same time.
     */
    var hiddenFraction by mutableFloatStateOf(0f)

    /** Engine view translation in pixels, below the visible top bars; zero when there are no top bars. */
    val engineViewTranslationY
        get() = topBarsHeightPx + topBarsOffsetPx

    /** Top bars offset in pixels for the given [hiddenFraction] of their height. Either negative or zero. */
    val topBarsOffsetPx
        get() = -(hiddenFraction * topBarsHeightPx).roundToInt()

    /** Bottom bars offset in pixels for the given [hiddenFraction] of their height. Either positive or zero. */
    val bottomBarsOffsetPx
        get() = (hiddenFraction * bottomBarsHeightPx).roundToInt()

    /**
     * Moves the bars by [delta] pixels, with positive values hiding them. Uses the top bars' height when they show more
     * than the status bar area so that they follow [delta] 1:1, otherwise the bottom bars' height. Clamps
     * [hiddenFraction] to `[0f, 1f]` and does nothing when neither bar stack has a measured height.
     */
    fun scrollBy(delta: Float) {
        val leadingBarHeight = if (topBarsHeightPx > topSystemBarHeightPx) topBarsHeightPx else bottomBarsHeightPx
        if (leadingBarHeight > 0) {
            hiddenFraction = (hiddenFraction + delta / leadingBarHeight).coerceIn(0f, 1f)
        }
    }
}

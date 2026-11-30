/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Default values for [BrowserChromeHost]. */
object BrowserChromeDefaults {
    /**
     * The default pull-to-refresh indicator of [BrowserChromeHost], to be placed in its `pullToRefreshIndicator` slot.
     *
     * @param state [BrowserChromeState] whose pull distance and [BrowserChromeState.isRefreshing] the indicator shows.
     * @param modifier [Modifier] applied to the indicator, for example to align it in the [BoxScope] of the slot.
     * @param containerColor Color of the circle behind the indicator.
     * @param color Color of the arrow and the progress indicator.
     */
    @Composable
    fun PullToRefreshIndicator(
        state: BrowserChromeState,
        modifier: Modifier = Modifier,
        containerColor: Color = PullToRefreshDefaults.indicatorContainerColor,
        color: Color = PullToRefreshDefaults.indicatorColor,
    ) {
        PullToRefreshDefaults.Indicator(
            state = state.pullToRefreshState,
            isRefreshing = state.isRefreshing,
            modifier = modifier,
            containerColor = containerColor,
            color = color,
            maxDistance = PullToRefreshDefaults.PositionalThreshold,
        )
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.Channel
import mozilla.components.browser.chrome.utils.ChromeLayoutState
import mozilla.components.browser.chrome.utils.ChromeMode
import mozilla.components.browser.chrome.utils.ChromeRequest

/** State holder controlling visibility, scroll locks, and expand/collapse requests for [BrowserChromeHost]. */
@Stable
class BrowserChromeState {
    internal val layoutState = ChromeLayoutState()

    internal val scrollLocks = mutableStateSetOf<ScrollLock>()

    /** Whether the bars are shown. Set to false for fullscreen: the content then covers the whole host. */
    var isVisible: Boolean by mutableStateOf(true)

    /** Whether pulling down at the top of the page refreshes it. Only applies when the host has an onRefresh. */
    var isPullToRefreshEnabled: Boolean by mutableStateOf(true)

    /**
     * Whether the content is shortened to stay above the keyboard. When false, the keyboard covers the bottom of the
     * content while the bars still move above it, for content that should not move, such as a homepage. The keyboard
     * insets are then not consumed, so content children that need to stay visible can pad themselves with them.
     */
    var isContentResizedByKeyboard: Boolean by mutableStateOf(true)

    /**
     * Whether a refresh started from pull to refresh is in progress. The app sets it when it starts the refresh in
     * `onRefresh` and clears it when the refresh ends. While true the indicator stays at the threshold and pulls are
     * ignored.
     */
    var isRefreshing: Boolean by mutableStateOf(false)

    internal val pullToRefreshState = PullToRefreshState()

    /**
     * How far the indicator is pulled, 1f at the threshold. Read it only in layout or drawing so pulls do not
     * recompose.
     */
    val pullToRefreshDistanceFraction: Float
        get() = pullToRefreshState.distanceFraction

    /** Fraction of the bars scrolled off screen: 0f fully shown, 1f fully hidden. */
    val hiddenFraction: Float
        get() = layoutState.hiddenFraction

    /**
     * Whether the bottom bars are drawn over the bottom of the content, so content anchored to its bottom must pad by
     * their height.
     */
    val contentOverlapsBottomBars: Boolean
        get() = mode == ChromeMode.Dynamic || mode == ChromeMode.DynamicShowing

    internal val mode: ChromeMode by derivedStateOf {
        when {
            !isVisible -> ChromeMode.Hidden
            ScrollLock.ActiveAccessibilityServices in scrollLocks -> ChromeMode.Fixed
            scrollLocks.isNotEmpty() -> ChromeMode.DynamicShowing
            else -> ChromeMode.Dynamic
        }
    }

    internal val chromeRequests = Channel<ChromeRequest>(Channel.CONFLATED)

    /** Animates the bars to fully shown; during a touch it is applied after the touch ends. */
    fun expand() {
        chromeRequests.trySend(ChromeRequest.EXPAND)
    }

    /** Animates the bars to fully hidden; during a touch it is applied after the touch ends. */
    fun collapse() {
        chromeRequests.trySend(ChromeRequest.COLLAPSE)
    }

    /** Stops the bars from following scrolling, keeping them where they are, until [enableScrolling]. */
    fun disableScrolling() {
        scrollLocks.add(ScrollLock.Content)
    }

    /** Lets the bars follow scrolling again after [disableScrolling]. */
    fun enableScrolling() {
        scrollLocks.remove(ScrollLock.Content)
    }

    internal sealed interface ScrollLock {
        data object Content : ScrollLock

        data object ActiveAccessibilityServices : ScrollLock
    }
}

/** Creates and remembers a [BrowserChromeState] across compositions. */
@Composable fun rememberBrowserChromeState(): BrowserChromeState = remember { BrowserChromeState() }

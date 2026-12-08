/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.receiveAsFlow
import mozilla.components.browser.chrome.BrowserChromeState.ScrollLock.ActiveAccessibilityServices
import mozilla.components.browser.chrome.utils.ChromeCoordinator
import mozilla.components.browser.chrome.utils.ChromeLayout
import mozilla.components.browser.chrome.utils.ChromeMode
import mozilla.components.browser.chrome.utils.PullToRefreshGestures
import mozilla.components.browser.chrome.utils.SystemBarsAutoHide
import mozilla.components.browser.chrome.utils.rememberAccessibilityState
import mozilla.components.compose.engine.WebContentState

/**
 * Hosts browser chrome bars around web [content], coordinating dynamic scrolling, snapping, fullscreen hiding,
 * accessibility fixed mode, keyboard handling, and optional system-bar auto-hide.
 *
 * The host must cover the whole window. With [hideSystemBarsOnScroll] set, the bars extend behind the system bars,
 * otherwise the host keeps the bars and [content] clear of them.
 *
 * The activity must use `android:windowSoftInputMode="adjustResize"`, so that the host moves the bars above the
 * keyboard instead of the system panning the whole window.
 *
 * Keyboard and bottom-bar insets:
 * - The [content] slot consumes the keyboard inset already removed from the content height, so `imePadding()` or IME
 *   `windowInsetsPadding` inside it only pads by what the keyboard still covers.
 * - Use [BrowserChromeState.contentOverlapsBottomBars] to know whether content anchored to the bottom must also pad by
 *   the bottom bars' height.
 *
 * Recomposition rules:
 * - Neither [content], any bar slot, nor [snackbarHost] recomposes while scrolling, snapping, or animating the bars;
 *   `hiddenFraction`, bar heights, and bar offsets are read only in measure/placement and snapshot flows.
 * - `state.mode` is read only in measure/placement and snapshot flows.
 * - The slot lambdas are passed straight through with no extra state reads around them.
 *
 * Known limitation: an edge flick is not recognised when Gecko's input result for the touch arrives after the finger
 * lifts (pages with non-passive touch listeners).
 *
 * Example:
 * ```kotlin
 * val contentState = rememberWebContentState(engine)
 * val chromeState = rememberBrowserChromeState()
 * val snackbarHostState = remember { SnackbarHostState() }
 * BrowserChromeHost(
 *     contentState = contentState,
 *     chromeState = chromeState,
 *     bottomBars = { BrowserToolbar(toolbarStore) },
 *     snackbarHost = { SnackbarHost(snackbarHostState) },
 *     onRefresh = {
 *         chromeState.isRefreshing = true
 *         reload()
 *     },
 * ) {
 *     WebContent(contentState, store, Target.SelectedTab)
 * }
 * // Fullscreen: chromeState.isVisible = !tab.content.fullScreen
 * // Disable pull to refresh: chromeState.isPullToRefreshEnabled = !isPdf
 * // When the reload ends: chromeState.isRefreshing = false
 * ```
 *
 * @param contentState [WebContentState] of the [mozilla.components.compose.engine.WebContent] in [content], whose
 *   scrolling the bars follow.
 * @param modifier [Modifier] applied to the host layout.
 * @param chromeState [BrowserChromeState] controlling bar visibility, scroll locks, and expand/collapse animations.
 * @param hideSystemBarsOnScroll Whether scrolling the bars off screen should also draw behind and hide the system bars.
 *   Requires an edge-to-edge activity.
 * @param topBars Dynamic top bars that scroll off screen with the page.
 * @param topStickyBars Sticky bars anchored below [topBars] that shorten the web content.
 * @param bottomStickyBars Sticky bars anchored above [bottomBars] that shorten the web content.
 * @param bottomBars Dynamic bottom bars that scroll off screen with the page.
 * @param snackbarHost Snackbars, or other transient messages, placed above the bottom sticky bars, else the bottom
 *   bars, and moving with them while they scroll. When the bars are hidden or scrolled away it sits above the keyboard
 *   and the navigation bar. Touches on it never reach the content or move the bars. Typically a `SnackbarHost`. Its
 *   content provides its own margin.
 * @param onRefresh Called when the user releases a pull-to-refresh past the threshold. The app sets
 *   [BrowserChromeState.isRefreshing] to true when it starts the refresh and to false when it ends. `null` disables
 *   pull to refresh and draws no indicator.
 * @param pullToRefreshIndicator Indicator drawn over the top of the content, composed only when [onRefresh] is set.
 *   Defaults to [BrowserChromeDefaults.PullToRefreshIndicator].
 * @param content The web content slot framed by the bars.
 */
@Suppress("LongParameterList")
@Composable
fun BrowserChromeHost(
    contentState: WebContentState,
    modifier: Modifier = Modifier,
    chromeState: BrowserChromeState = rememberBrowserChromeState(),
    hideSystemBarsOnScroll: Boolean = false,
    topBars: @Composable () -> Unit = {},
    topStickyBars: @Composable () -> Unit = {},
    bottomStickyBars: @Composable () -> Unit = {},
    bottomBars: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    onRefresh: (() -> Unit)? = null,
    pullToRefreshIndicator: @Composable BoxScope.(BrowserChromeState) -> Unit = {
        BrowserChromeDefaults.PullToRefreshIndicator(it, Modifier.align(Alignment.TopCenter))
    },
    content: @Composable () -> Unit,
) {
    val accessibilityState = rememberAccessibilityState()
    DisposableEffect(chromeState, accessibilityState) {
        val areA11yServicesActive =
            accessibilityState.touchExplorationIsEnabled || accessibilityState.switchServiceIsEnabled
        if (areA11yServicesActive) {
            chromeState.scrollLocks.add(ActiveAccessibilityServices)
        }
        onDispose { chromeState.scrollLocks.remove(ActiveAccessibilityServices) }
    }

    val minimumFlingVelocity = LocalViewConfiguration.current.minimumFlingVelocity
    val scope = rememberCoroutineScope()
    val pullToRefreshGestures =
        rememberPullToRefreshGestures(
            scope = scope,
            chromeState = chromeState,
            contentState = contentState,
            onRefresh = onRefresh,
        )

    val coordinator =
        remember(chromeState, scope, contentState, minimumFlingVelocity, pullToRefreshGestures) {
            ChromeCoordinator(
                scope = scope,
                state = chromeState,
                webContent = contentState,
                minFlingVelocity = minimumFlingVelocity,
                extraListener = pullToRefreshGestures,
            )
        }
    DisposableEffect(coordinator) { onDispose { coordinator.cancel() } }

    LaunchedEffect(coordinator) {
        coordinator.run(chromeState.chromeRequests.receiveAsFlow(), contentState.verticalScrollDelta)
    }

    if (hideSystemBarsOnScroll) {
        SystemBarsAutoHide(layoutState = chromeState.layoutState, mode = { chromeState.mode })
    }

    ChromeLayout(
        topBars = topBars,
        topStickyBars = topStickyBars,
        bottomStickyBars = bottomStickyBars,
        bottomBars = bottomBars,
        snackbarHost = snackbarHost,
        content = content,
        state = chromeState,
        webContent = contentState,
        gestureListener = coordinator,
        drawBehindSystemBars = hideSystemBarsOnScroll,
        pullToRefreshIndicator = if (onRefresh != null) pullToRefreshIndicator else null,
        modifier = modifier,
    )
}

@Composable
private fun rememberPullToRefreshGestures(
    scope: CoroutineScope,
    chromeState: BrowserChromeState,
    contentState: WebContentState,
    onRefresh: (() -> Unit)?,
): PullToRefreshGestures {
    val hasPullToRefresh = onRefresh != null
    val updatedOnRefresh = rememberUpdatedState(onRefresh)

    LaunchedEffect(chromeState, hasPullToRefresh) {
        val pullState = chromeState.pullToRefreshState
        snapshotFlow { hasPullToRefresh && chromeState.isRefreshing }
            .collect { refreshing ->
                if (refreshing) {
                    pullState.animateToThreshold()
                } else if (pullState.distanceFraction > 0f) {
                    pullState.animateToHidden()
                }
            }
    }

    val density = LocalDensity.current
    val gestures =
        remember(scope, contentState, chromeState, density) {
            PullToRefreshGestures(
                scope = scope,
                state = chromeState.pullToRefreshState,
                webContent = contentState,
                thresholdPx = with(density) { PullToRefreshDefaults.PositionalThreshold.toPx() },
                isRefreshing = { chromeState.isRefreshing },
                enabled = { updatedOnRefresh.value != null && chromeState.isPullToRefreshEnabled },
                onRefresh = { updatedOnRefresh.value?.invoke() },
                isChromeHidden = { chromeState.mode == ChromeMode.Hidden },
            )
        }
    DisposableEffect(gestures) { onDispose { gestures.cancel() } }
    LaunchedEffect(gestures) {
        snapshotFlow { gestures.isAllowed() }
            .collect { allowed ->
                if (!allowed) gestures.cancelActivePull()
            }
    }
    return gestures
}

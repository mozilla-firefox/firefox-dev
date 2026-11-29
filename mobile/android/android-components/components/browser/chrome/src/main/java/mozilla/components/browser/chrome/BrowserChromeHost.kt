/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalViewConfiguration
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import mozilla.components.browser.chrome.BrowserChromeState.ScrollLock.ActiveAccessibilityServices
import mozilla.components.compose.engine.WebContentState

/**
 * Hosts browser chrome bars around web [content], coordinating dynamic scrolling, snapping, fullscreen hiding,
 * accessibility fixed mode, keyboard handling, and optional system-bar auto-hide.
 *
 * The host must end at the top of the navigation bar unless [hideSystemBarsOnScroll] is set, because keyboard inset
 * placement excludes the navigation bar height.
 *
 * Keyboard and bottom-bar insets:
 * - The [content] slot consumes the keyboard inset already removed from the content height, so `imePadding()` or IME
 *   `windowInsetsPadding` inside it only pads by what the keyboard still covers.
 * - Use [BrowserChromeState.contentOverlapsBottomBars] to know whether content anchored to the bottom must also pad by
 *   the bottom bars' height.
 *
 * Recomposition rules:
 * - Neither [content] nor any bar slot recomposes while scrolling, snapping, or animating the bars; `hiddenFraction`,
 *   bar heights, and bar offsets are read only in measure/placement and snapshot flows.
 * - `state.mode` is read only in measure/placement and snapshot flows.
 * - The slot lambdas are passed straight through with no extra state reads around them.
 *
 * Known limitation: an edge flick is not recognised when Gecko's input result for the touch arrives after the finger
 * lifts (pages with non-passive touch listeners).
 *
 * Example:
 * ```kotlin
 * val webContentState = rememberWebContentState()
 * val chromeState = rememberBrowserChromeState()
 * BrowserChromeHost(
 *     webContentState = webContentState,
 *     state = chromeState,
 *     bottomBars = { BrowserToolbar(toolbarStore) },
 * ) {
 *     WebContent(engine, store, Target.SelectedTab, state = webContentState)
 * }
 * // Fullscreen: chromeState.isVisible = !tab.content.fullScreen
 * ```
 *
 * @param webContentState [WebContentState] supplying the [mozilla.components.concept.engine.EngineView].
 * @param modifier [Modifier] applied to the host layout.
 * @param state [BrowserChromeState] controlling bar visibility, scroll locks, and expand/collapse animations.
 * @param hideSystemBarsOnScroll Whether scrolling the bars off screen should also draw behind and hide the system bars.
 * @param topBars Dynamic top bars that scroll off screen with the page.
 * @param topStickyBars Sticky bars anchored below [topBars] that shorten the web content.
 * @param bottomStickyBars Sticky bars anchored above [bottomBars] that shorten the web content.
 * @param bottomBars Dynamic bottom bars that scroll off screen with the page.
 * @param content The web content slot framed by the bars.
 */
@Suppress("LongParameterList")
@Composable
fun BrowserChromeHost(
    webContentState: WebContentState,
    modifier: Modifier = Modifier,
    state: BrowserChromeState = rememberBrowserChromeState(),
    hideSystemBarsOnScroll: Boolean = false,
    topBars: @Composable () -> Unit = {},
    topStickyBars: @Composable () -> Unit = {},
    bottomStickyBars: @Composable () -> Unit = {},
    bottomBars: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val accessibilityState = rememberAccessibilityState()
    val a11yLocked = accessibilityState.touchExplorationIsEnabled || accessibilityState.switchServiceIsEnabled
    DisposableEffect(state, a11yLocked) {
        if (a11yLocked) {
            state.scrollLocks.add(ActiveAccessibilityServices)
        }
        onDispose { state.scrollLocks.remove(ActiveAccessibilityServices) }
    }

    val minFlingVelocity = LocalViewConfiguration.current.minimumFlingVelocity
    val scope = rememberCoroutineScope()
    val coordinator =
        remember(state, scope, webContentState, minFlingVelocity) {
            ChromeCoordinator(
                scope = scope,
                state = state,
                engineView = { webContentState.engineView },
                minFlingVelocity = minFlingVelocity,
            )
        }
    DisposableEffect(coordinator) { onDispose { coordinator.cancel() } }

    val engineSync = remember(state) { EngineViewSync() }

    LaunchedEffect(coordinator) {
        val requests = state.chromeRequests.receiveAsFlow()
        snapshotFlow { webContentState.engineView }
            .collectLatest { view -> coordinator.run(requests, view?.verticalScrollDelta ?: emptyFlow()) }
    }

    if (hideSystemBarsOnScroll) {
        SystemBarsAutoHide(layoutState = state.layoutState, mode = { state.mode })
    }

    ChromeLayout(
        topBars = topBars,
        topStickyBars = topStickyBars,
        bottomStickyBars = bottomStickyBars,
        bottomBars = bottomBars,
        content = content,
        state = state,
        engineSync = engineSync,
        engineView = { webContentState.engineView },
        gestureListener = coordinator,
        drawBehindSystemBars = hideSystemBarsOnScroll,
        modifier = modifier,
    )
}

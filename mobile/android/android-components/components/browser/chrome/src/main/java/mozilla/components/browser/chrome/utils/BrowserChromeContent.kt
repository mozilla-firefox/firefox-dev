/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import mozilla.components.browser.chrome.BrowserChromeState
import mozilla.components.compose.engine.WebContentState

private const val BAR_SLOTS_COUNT = 4
private const val TOP_BARS_INDEX = 0
private const val TOP_STICKY_BARS_INDEX = 1
private const val BOTTOM_STICKY_BARS_INDEX = 2
private const val BOTTOM_BARS_INDEX = 3

private const val CONTENT_SLOT = 0
private const val PULL_TO_REFRESH_SLOT = 1
private const val TOP_BARS_SLOT = 2
private const val TOP_STICKY_BARS_SLOT = 3
private const val BOTTOM_STICKY_BARS_SLOT = 4
private const val BOTTOM_BARS_SLOT = 5

/**
 * Frames [content] with top/bottom scrollable bars and the sticky bars anchored to them, synchronizing the web content
 * and placing bars during the layout placement phase so scrolling causes no recomposition or content re-measurement.
 */
@OptIn(ExperimentalLayoutApi::class)
@Suppress("LongParameterList")
@Composable
internal fun ChromeLayout(
    topBars: @Composable () -> Unit,
    topStickyBars: @Composable () -> Unit,
    bottomStickyBars: @Composable () -> Unit,
    bottomBars: @Composable () -> Unit,
    content: @Composable () -> Unit,
    state: BrowserChromeState,
    webContent: WebContentState,
    gestureListener: ChromeGestureListener,
    drawBehindSystemBars: Boolean,
    pullToRefreshIndicator: (@Composable BoxScope.(BrowserChromeState) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val hitAreas = remember { BarHitAreas() }
    val imeHolder = remember { ContentIme() }
    val navigationBarsInsets = WindowInsets.navigationBarsIgnoringVisibility
    val removedImeInsets =
        remember(imeHolder, navigationBarsInsets, drawBehindSystemBars) {
            RemovedImeInsets(
                holder = imeHolder,
                navigationBarsInsets = navigationBarsInsets,
                drawBehindSystemBars = drawBehindSystemBars,
            )
        }
    val imeInsets = WindowInsets.ime.exclude(navigationBarsInsets)
    val imeTargetInsets = WindowInsets.imeAnimationTarget.exclude(navigationBarsInsets)
    val topSystemBarInsets =
        if (drawBehindSystemBars) WindowInsets.statusBarsIgnoringVisibility.only(WindowInsetsSides.Top) else NoInsets
    val bottomSystemBarInsets =
        if (drawBehindSystemBars) navigationBarsInsets.only(WindowInsetsSides.Bottom) else NoInsets

    Layout(
        contents =
            listOf(
                { Box(Modifier.consumeWindowInsets(removedImeInsets), propagateMinConstraints = true) { content() } },
                {
                    if (pullToRefreshIndicator != null) {
                        Box(Modifier.clipToBounds()) { pullToRefreshIndicator(state) }
                    }
                },
                { BarsSink { ChromeBarsSurface(topSystemBarInsets, topBars) } },
                { BarsSink(topStickyBars) },
                { BarsSink(bottomStickyBars) },
                { BarsSink { ChromeBarsSurface(bottomSystemBarInsets, bottomBars) } },
            ),
        modifier =
            modifier
                .fillMaxSize()
                .then(if (drawBehindSystemBars) Modifier else Modifier.windowInsetsPadding(WindowInsets.systemBars))
                .clipToBounds()
                .observeChromeGestures(gestureListener, ignoreDownAt = hitAreas::contains),
    ) { measurables, constraints ->
        measureAndPlaceChrome(
            measurables = measurables,
            constraints = constraints,
            state = state,
            insets = ChromeInsets(imeInsets, imeTargetInsets, topSystemBarInsets),
            imeHolder = imeHolder,
            hitAreas = hitAreas,
            webContent = webContent,
        )
    }
}

private class ChromeInsets(
    val ime: WindowInsets,
    val imeTarget: WindowInsets,
    val topSystemBar: WindowInsets,
)

private class MeasuredChrome(
    val content: List<Placeable>,
    val pullToRefresh: List<Placeable>,
    val topBar: Placeable?,
    val topSticky: Placeable?,
    val bottomSticky: Placeable?,
    val bottomBar: Placeable?,
) {
    val topBarHeight: Int
        get() = topBar?.height ?: 0

    val topStickyHeight: Int
        get() = topSticky?.height ?: 0

    val bottomStickyHeight: Int
        get() = bottomSticky?.height ?: 0

    val bottomBarHeight: Int
        get() = bottomBar?.height ?: 0
}

@Suppress("LongParameterList")
private fun MeasureScope.measureAndPlaceChrome(
    measurables: List<List<Measurable>>,
    constraints: Constraints,
    state: BrowserChromeState,
    insets: ChromeInsets,
    imeHolder: ContentIme,
    hitAreas: BarHitAreas,
    webContent: WebContentState,
): MeasureResult {
    val contentMeasurables = measurables[CONTENT_SLOT]
    val pullToRefreshMeasurables = measurables[PULL_TO_REFRESH_SLOT]
    val topBarMeasurables = measurables[TOP_BARS_SLOT]
    val topStickyMeasurables = measurables[TOP_STICKY_BARS_SLOT]
    val bottomStickyMeasurables = measurables[BOTTOM_STICKY_BARS_SLOT]
    val bottomBarMeasurables = measurables[BOTTOM_BARS_SLOT]
    val layoutWidth = constraints.maxWidth
    val layoutHeight = constraints.maxHeight
    val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)

    val topBarPlaceable = topBarMeasurables.singleOrNull()?.measure(looseConstraints)
    val topStickyPlaceable = topStickyMeasurables.singleOrNull()?.measure(looseConstraints)
    val bottomStickyPlaceable = bottomStickyMeasurables.singleOrNull()?.measure(looseConstraints)
    val bottomBarPlaceable = bottomBarMeasurables.singleOrNull()?.measure(looseConstraints)

    val topBarHeight = topBarPlaceable?.height ?: 0
    val topStickyHeight = topStickyPlaceable?.height ?: 0
    val bottomStickyHeight = bottomStickyPlaceable?.height ?: 0
    val bottomBarHeight = bottomBarPlaceable?.height ?: 0

    val layoutState = state.layoutState
    layoutState.topBarsHeightPx = topBarHeight
    layoutState.topSystemBarHeightPx = insets.topSystemBar.getTop(this)
    layoutState.bottomBarsHeightPx = bottomBarHeight
    layoutState.topStickyBarsHeightPx = topStickyHeight
    layoutState.bottomStickyBarsHeightPx = bottomStickyHeight

    val settledIme =
        updateSettledIme(
            currentIme = insets.ime.getBottom(this),
            targetIme = insets.imeTarget.getBottom(this),
            imeHolder = imeHolder,
        )
    val contentImeBottom = if (state.isContentResizedByKeyboard) settledIme else 0
    val mode = state.mode
    imeHolder.removed = if (mode == ChromeMode.Hidden) 0 else contentImeBottom
    val contentHeight =
        computeContentHeight(
            mode = mode,
            layoutHeight = layoutHeight,
            contentImeBottom = contentImeBottom,
            topBarHeight = topBarHeight,
            topStickyHeight = topStickyHeight,
            bottomBarHeight = bottomBarHeight,
            bottomStickyHeight = bottomStickyHeight,
        )
    val contentConstraints = Constraints.fixed(layoutWidth, contentHeight)
    val contentPlaceables = contentMeasurables.map { it.measure(contentConstraints) }
    val pullToRefreshPlaceables = pullToRefreshMeasurables.map { it.measure(contentConstraints) }
    val measured =
        MeasuredChrome(
            content = contentPlaceables,
            pullToRefresh = pullToRefreshPlaceables,
            topBar = topBarPlaceable,
            topSticky = topStickyPlaceable,
            bottomSticky = bottomStickyPlaceable,
            bottomBar = bottomBarPlaceable,
        )

    return layout(layoutWidth, layoutHeight) {
        webContent.syncDynamicToolbar(mode, layoutState)
        placeChrome(
            measured = measured,
            mode = mode,
            layoutState = layoutState,
            layoutWidth = layoutWidth,
            layoutHeight = layoutHeight,
            layoutDirection = layoutDirection,
            imeBottomPx = insets.ime.getBottom(this@measureAndPlaceChrome),
            hitAreas = hitAreas,
        )
    }
}

@VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
internal fun updateSettledIme(currentIme: Int, targetIme: Int, imeHolder: ContentIme): Int {
    if (targetIme < imeHolder.settled) {
        imeHolder.settled = targetIme
    }
    if (currentIme == targetIme) {
        imeHolder.settled = currentIme
    }
    return minOf(targetIme, imeHolder.settled)
}

@Suppress("LongParameterList")
private fun computeContentHeight(
    mode: ChromeMode,
    layoutHeight: Int,
    contentImeBottom: Int,
    topBarHeight: Int,
    topStickyHeight: Int,
    bottomBarHeight: Int,
    bottomStickyHeight: Int,
): Int =
    when (mode) {
        ChromeMode.Hidden -> layoutHeight
        ChromeMode.Fixed ->
            layoutHeight - contentImeBottom - topBarHeight - topStickyHeight - bottomBarHeight - bottomStickyHeight
        else -> layoutHeight - contentImeBottom - topStickyHeight - bottomStickyHeight
    }.coerceAtLeast(0)

@Suppress("LongParameterList")
private fun Placeable.PlacementScope.placeChrome(
    measured: MeasuredChrome,
    mode: ChromeMode,
    layoutState: ChromeLayoutState,
    layoutWidth: Int,
    layoutHeight: Int,
    layoutDirection: LayoutDirection,
    imeBottomPx: Int,
    hitAreas: BarHitAreas,
) {
    val contentY =
        when (mode) {
            ChromeMode.Hidden -> 0
            ChromeMode.Fixed -> measured.topBarHeight + measured.topStickyHeight
            else -> measured.topStickyHeight + layoutState.engineViewTranslationY
        }
    measured.content.forEach { placeable -> placeable.placeRelative(x = 0, y = contentY) }

    if (mode == ChromeMode.Hidden) {
        hitAreas.clear()
        return
    }

    measured.pullToRefresh.forEach { placeable -> placeable.placeRelative(x = 0, y = contentY) }

    val topOffset = if (mode == ChromeMode.Fixed) 0 else layoutState.topBarsOffsetPx
    val bottomOffset = if (mode == ChromeMode.Fixed) 0 else layoutState.bottomBarsOffsetPx

    var currentTopY = topOffset
    hitAreas.rects[TOP_BARS_INDEX] =
        placeBarStack(
            measured.topBar,
            startY = currentTopY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )
    currentTopY += measured.topBarHeight

    hitAreas.rects[TOP_STICKY_BARS_INDEX] =
        placeBarStack(
            measured.topSticky,
            startY = currentTopY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )

    val bottomBarStartY = layoutHeight - imeBottomPx - measured.bottomBarHeight + bottomOffset
    hitAreas.rects[BOTTOM_BARS_INDEX] =
        placeBarStack(
            measured.bottomBar,
            startY = bottomBarStartY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )

    val bottomStickyStartY = bottomBarStartY - measured.bottomStickyHeight
    hitAreas.rects[BOTTOM_STICKY_BARS_INDEX] =
        placeBarStack(
            measured.bottomSticky,
            startY = bottomStickyStartY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )
}

private fun Placeable.PlacementScope.placeBarStack(
    placeable: Placeable?,
    startY: Int,
    layoutWidth: Int,
    layoutDirection: LayoutDirection,
): IntRect? {
    if (placeable == null) return null
    placeable.placeRelative(x = 0, y = startY)
    if (placeable.width <= 0 || placeable.height <= 0) return null
    val left = if (layoutDirection == LayoutDirection.Rtl) layoutWidth - placeable.width else 0
    return IntRect(
        left = left,
        top = startY,
        right = left + placeable.width,
        bottom = startY + placeable.height,
    )
}

private class BarHitAreas {
    val rects = arrayOfNulls<IntRect>(BAR_SLOTS_COUNT)

    fun contains(point: Offset): Boolean {
        val x = point.x.roundToInt()
        val y = point.y.roundToInt()
        return rects.any { rect ->
            rect != null && x in rect.left until rect.right && y in rect.top until rect.bottom
        }
    }

    fun clear() {
        rects.fill(null)
    }
}

@VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
internal class ContentIme {
    var settled: Int = 0
    var removed: Int by mutableIntStateOf(0)
}

private class RemovedImeInsets(
    private val holder: ContentIme,
    private val navigationBarsInsets: WindowInsets,
    private val drawBehindSystemBars: Boolean,
) : WindowInsets {
    override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int = 0

    override fun getTop(density: Density): Int = 0

    override fun getRight(density: Density, layoutDirection: LayoutDirection): Int = 0

    override fun getBottom(density: Density): Int =
        holder.removed + if (drawBehindSystemBars) 0 else navigationBarsInsets.getBottom(density)
}

private val NoInsets = WindowInsets(0, 0, 0, 0)

/**
 * Makes a bar slot a hit target so touches on bar padding never pass through to the content underneath, without
 * consuming events needed by the bar's own children.
 */
@Composable
private fun BarsSink(content: @Composable () -> Unit) {
    Column(
        modifier =
            Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                    }
                }
            }
    ) {
        content()
    }
}

/**
 * Draws [content] full width on the theme's surface color, so that bars with partly transparent backgrounds, like the
 * tab strip, don't show the page through them. The surface also covers the [systemBarInsets] next to [content].
 */
@Composable
private fun ChromeBarsSurface(systemBarInsets: WindowInsets, content: @Composable () -> Unit) {
    Column(
        modifier =
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(systemBarInsets)
    ) {
        content()
    }
}

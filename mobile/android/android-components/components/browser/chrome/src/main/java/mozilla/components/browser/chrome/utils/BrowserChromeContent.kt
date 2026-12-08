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
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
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

private const val HIT_AREAS_COUNT = 5
private const val TOP_BARS_INDEX = 0
private const val TOP_STICKY_BARS_INDEX = 1
private const val BOTTOM_STICKY_BARS_INDEX = 2
private const val BOTTOM_BARS_INDEX = 3
private const val SNACKBAR_HOST_INDEX = 4

private const val CONTENT_SLOT = 0
private const val PULL_TO_REFRESH_SLOT = 1
private const val TOP_BARS_SLOT = 2
private const val TOP_STICKY_BARS_SLOT = 3
private const val BOTTOM_STICKY_BARS_SLOT = 4
private const val BOTTOM_BARS_SLOT = 5
private const val SNACKBAR_HOST_SLOT = 6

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
    snackbarHost: @Composable () -> Unit,
    content: @Composable () -> Unit,
    state: BrowserChromeState,
    webContent: WebContentState,
    gestureListener: ChromeGestureListener,
    drawBehindSystemBars: Boolean,
    pullToRefreshIndicator: (@Composable BoxScope.(BrowserChromeState) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val hitAreas = remember { ChromeHitAreas() }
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
    val snackbarFloorInsets =
        if (drawBehindSystemBars) {
            WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)
        } else {
            WindowInsets.ime.exclude(WindowInsets.systemBars).only(WindowInsetsSides.Bottom)
        }
    val snackbarSideInsets =
        if (drawBehindSystemBars) {
            navigationBarsInsets.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
        } else {
            WindowInsets.safeDrawing.exclude(WindowInsets.systemBars).only(WindowInsetsSides.Horizontal)
        }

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
                { SnackbarHostSink(snackbarHost) },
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
            insets =
                ChromeInsets(
                    ime = imeInsets,
                    imeTarget = imeTargetInsets,
                    topSystemBar = topSystemBarInsets,
                    snackbarFloor = snackbarFloorInsets,
                    snackbarSides = snackbarSideInsets,
                ),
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
    val snackbarFloor: WindowInsets,
    val snackbarSides: WindowInsets,
)

private class SnackbarBounds(
    val floorPx: Int,
    val sideLeftPx: Int,
    val sideRightPx: Int,
)

private class MeasuredSlots(
    val topBar: Placeable?,
    val topSticky: Placeable?,
    val bottomSticky: Placeable?,
    val bottomBar: Placeable?,
    val snackbarHost: Placeable?,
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

private class MeasuredChrome(
    val content: List<Placeable>,
    val pullToRefresh: List<Placeable>,
    val slots: MeasuredSlots,
)

private fun measureSlots(
    measurables: List<List<Measurable>>,
    looseConstraints: Constraints,
    snackbarConstraints: Constraints,
): MeasuredSlots =
    MeasuredSlots(
        topBar = measurables[TOP_BARS_SLOT].singleOrNull()?.measure(looseConstraints),
        topSticky = measurables[TOP_STICKY_BARS_SLOT].singleOrNull()?.measure(looseConstraints),
        bottomSticky = measurables[BOTTOM_STICKY_BARS_SLOT].singleOrNull()?.measure(looseConstraints),
        bottomBar = measurables[BOTTOM_BARS_SLOT].singleOrNull()?.measure(looseConstraints),
        snackbarHost = measurables[SNACKBAR_HOST_SLOT].singleOrNull()?.measure(snackbarConstraints),
    )

@Suppress("LongParameterList")
private fun MeasureScope.measureAndPlaceChrome(
    measurables: List<List<Measurable>>,
    constraints: Constraints,
    state: BrowserChromeState,
    insets: ChromeInsets,
    imeHolder: ContentIme,
    hitAreas: ChromeHitAreas,
    webContent: WebContentState,
): MeasureResult {
    val layoutWidth = constraints.maxWidth
    val layoutHeight = constraints.maxHeight
    val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
    val sideLeft = insets.snackbarSides.getLeft(this, layoutDirection)
    val sideRight = insets.snackbarSides.getRight(this, layoutDirection)
    val snackbarConstraints = looseConstraints.copy(maxWidth = (layoutWidth - sideLeft - sideRight).coerceAtLeast(0))
    val slots = measureSlots(measurables, looseConstraints, snackbarConstraints)

    val layoutState = state.layoutState
    layoutState.topBarsHeightPx = slots.topBarHeight
    layoutState.topSystemBarHeightPx = insets.topSystemBar.getTop(this)
    layoutState.bottomBarsHeightPx = slots.bottomBarHeight
    layoutState.topStickyBarsHeightPx = slots.topStickyHeight
    layoutState.bottomStickyBarsHeightPx = slots.bottomStickyHeight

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
            topBarHeight = slots.topBarHeight,
            topStickyHeight = slots.topStickyHeight,
            bottomBarHeight = slots.bottomBarHeight,
            bottomStickyHeight = slots.bottomStickyHeight,
        )
    val contentConstraints = Constraints.fixed(layoutWidth, contentHeight)
    val measured =
        MeasuredChrome(
            content = measurables[CONTENT_SLOT].map { it.measure(contentConstraints) },
            pullToRefresh = measurables[PULL_TO_REFRESH_SLOT].map { it.measure(contentConstraints) },
            slots = slots,
        )

    return layout(layoutWidth, layoutHeight) {
        webContent.syncDynamicToolbar(mode, layoutState)
        val snackbarFloorPx = layoutHeight - insets.snackbarFloor.getBottom(this@measureAndPlaceChrome)
        placeChrome(
            measured = measured,
            mode = mode,
            layoutState = layoutState,
            layoutWidth = layoutWidth,
            layoutHeight = layoutHeight,
            layoutDirection = layoutDirection,
            imeBottomPx = insets.ime.getBottom(this@measureAndPlaceChrome),
            snackbarBounds =
                SnackbarBounds(
                    floorPx = snackbarFloorPx,
                    sideLeftPx = sideLeft,
                    sideRightPx = sideRight,
                ),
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
    snackbarBounds: SnackbarBounds,
    hitAreas: ChromeHitAreas,
) {
    val contentY =
        when (mode) {
            ChromeMode.Hidden -> 0
            ChromeMode.Fixed -> measured.slots.topBarHeight + measured.slots.topStickyHeight
            else -> measured.slots.topStickyHeight + layoutState.engineViewTranslationY
        }
    measured.content.forEach { placeable -> placeable.placeRelative(x = 0, y = contentY) }

    if (mode == ChromeMode.Hidden) {
        hitAreas.clear()
        hitAreas.rects[SNACKBAR_HOST_INDEX] =
            placeSnackbarHost(
                placeable = measured.slots.snackbarHost,
                bottomY = snackbarBounds.floorPx,
                layoutWidth = layoutWidth,
                bounds = snackbarBounds,
            )
        return
    }

    measured.pullToRefresh.forEach { placeable -> placeable.placeRelative(x = 0, y = contentY) }

    val topOffset = if (mode == ChromeMode.Fixed) 0 else layoutState.topBarsOffsetPx
    val bottomOffset = if (mode == ChromeMode.Fixed) 0 else layoutState.bottomBarsOffsetPx

    var currentTopY = topOffset
    hitAreas.rects[TOP_BARS_INDEX] =
        placeBarStack(
            measured.slots.topBar,
            startY = currentTopY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )
    currentTopY += measured.slots.topBarHeight

    hitAreas.rects[TOP_STICKY_BARS_INDEX] =
        placeBarStack(
            measured.slots.topSticky,
            startY = currentTopY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )

    val bottomBarStartY = layoutHeight - imeBottomPx - measured.slots.bottomBarHeight + bottomOffset
    hitAreas.rects[BOTTOM_BARS_INDEX] =
        placeBarStack(
            measured.slots.bottomBar,
            startY = bottomBarStartY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )

    val bottomStickyStartY = bottomBarStartY - measured.slots.bottomStickyHeight
    hitAreas.rects[BOTTOM_STICKY_BARS_INDEX] =
        placeBarStack(
            measured.slots.bottomSticky,
            startY = bottomStickyStartY,
            layoutWidth = layoutWidth,
            layoutDirection = layoutDirection,
        )

    hitAreas.rects[SNACKBAR_HOST_INDEX] =
        placeSnackbarHost(
            placeable = measured.slots.snackbarHost,
            bottomY = minOf(bottomStickyStartY, snackbarBounds.floorPx),
            layoutWidth = layoutWidth,
            bounds = snackbarBounds,
        )
}

private fun Placeable.PlacementScope.placeSnackbarHost(
    placeable: Placeable?,
    bottomY: Int,
    layoutWidth: Int,
    bounds: SnackbarBounds,
): IntRect? {
    if (placeable == null) return null
    val maxX = (layoutWidth - bounds.sideRightPx - placeable.width).coerceAtLeast(bounds.sideLeftPx)
    val x = ((layoutWidth - placeable.width) / 2).coerceIn(bounds.sideLeftPx, maxX)
    val y = bottomY - placeable.height
    placeable.place(x = x, y = y)
    if (placeable.width <= 0 || placeable.height <= 0) return null
    return IntRect(
        left = x,
        top = y,
        right = x + placeable.width,
        bottom = y + placeable.height,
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

private class ChromeHitAreas {
    val rects = arrayOfNulls<IntRect>(HIT_AREAS_COUNT)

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

/** Makes the snackbar slot a hit target so touches on its outer margin never pass through to the content underneath. */
@Composable
private fun SnackbarHostSink(content: @Composable () -> Unit) {
    Box(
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

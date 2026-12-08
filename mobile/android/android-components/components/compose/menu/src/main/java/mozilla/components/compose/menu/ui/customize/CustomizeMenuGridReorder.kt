/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.menu.ui.customize

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import mozilla.components.compose.base.theme.AcornTheme
import mozilla.components.compose.draggable.InteractionState
import mozilla.components.compose.draggable.ListInteractionState

/**
 * Tracks whether any grid section on the customize menu screen is currently dragging one of its items, so at most one
 * grid drags at a time and section drags and list scrolling are blocked while it does.
 */
internal class GridItemDragState {
    private var owner by mutableStateOf<Any?>(null)

    /** Whether a grid item is currently being dragged. */
    val isDragging: Boolean
        get() = owner != null

    /** Acquire the drag for [owner] if no other grid is dragging. Returns whether it was acquired. */
    fun tryAcquire(owner: Any): Boolean {
        if (this.owner != null) return false
        this.owner = owner
        return true
    }

    /** Release the drag if it is currently held by [owner]. */
    fun release(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
        }
    }
}

/** State of an in-place horizontal drag reordering the items of one grid section. */
internal class GridItemsReorderState {
    /** Model index of the item being dragged, or `null` when not dragging. */
    var from by mutableStateOf<Int?>(null)
        private set

    /** Physical horizontal displacement of the dragged item in pixels, right positive, clamped to the row. */
    var offset by mutableFloatStateOf(0f)
        private set

    /** Model index among the remaining items before which the drop line is shown, or `null` when none is shown. */
    var line by mutableStateOf<Int?>(null)
        private set

    /** Whether the finger moved at least the touch slop from the press point. */
    var isMoved by mutableStateOf(false)
        private set

    private var rowWidth by mutableFloatStateOf(0f)
    private var spacing by mutableFloatStateOf(0f)
    private var itemCount by mutableIntStateOf(0)
    private var isRtl by mutableStateOf(false)
    private var rawOffset = 0f

    /** Width of one item in the n-item layout measured at pickup, in pixels. */
    val itemWidth: Float
        get() = if (itemCount > 0) (rowWidth - (itemCount - 1) * spacing) / itemCount else 0f

    /** Physical left edge of the dragged item within the row, in pixels. */
    val draggedLeft: Float
        get() {
            val fromIndex = from ?: return 0f
            return physicalIndexOf(fromIndex) * pitch + offset
        }

    private val pitch: Float
        get() = itemWidth + spacing

    /** Start dragging the item under [pressX] within a row of width [rowWidth] and [itemCount] items. */
    fun start(
        pressX: Float,
        rowWidth: Float,
        spacing: Float,
        itemCount: Int,
        isRtl: Boolean,
    ) {
        val width = (rowWidth - (itemCount - 1) * spacing) / itemCount
        val slotPitch = width + spacing
        val physical = (pressX / slotPitch).toInt().coerceIn(0, itemCount - 1)
        this.rowWidth = rowWidth
        this.spacing = spacing
        this.itemCount = itemCount
        this.isRtl = isRtl
        this.from = if (isRtl) itemCount - 1 - physical else physical
        this.rawOffset = 0f
        this.offset = 0f
        this.line = null
        this.isMoved = false
    }

    /** Advance the drag by [deltaX] physical pixels and update the drop target once [reachedTouchSlop]. */
    fun dragBy(deltaX: Float, reachedTouchSlop: Boolean) {
        val fromIndex = from ?: return
        val physical = physicalIndexOf(fromIndex)
        rawOffset += deltaX
        offset = rawOffset.coerceIn(-physical * pitch, (itemCount - 1 - physical) * pitch)
        if (reachedTouchSlop) {
            isMoved = true
        }
        if (isMoved) {
            line = targetIndex(physical)
        }
    }

    /** Clear the drag state. */
    fun reset() {
        from = null
        rawOffset = 0f
        offset = 0f
        line = null
        isMoved = false
    }

    private fun physicalIndexOf(modelIndex: Int): Int = if (isRtl) itemCount - 1 - modelIndex else modelIndex

    private fun targetIndex(physicalFrom: Int): Int {
        val draggedCenter = physicalFrom * pitch + itemWidth / 2f + offset
        val otherCount = itemCount - 1
        val otherWidth = (rowWidth - (otherCount - 1) * spacing) / otherCount
        val otherPitch = otherWidth + spacing
        var target = 0
        for (k in 0 until otherCount) {
            val slot = if (isRtl) otherCount - 1 - k else k
            val center = slot * otherPitch + otherWidth / 2f
            val isBefore = if (isRtl) center > draggedCenter else center < draggedCenter
            if (isBefore) target++
        }
        return target
    }
}

/**
 * Reorder the items of a grid section horizontally after a long press.
 *
 * @param itemCount Number of items displayed in the grid.
 * @param isRtl Whether the layout direction is right-to-left.
 * @param reorderState State of this grid's drag.
 * @param interactionState State of dragging the sections of the list.
 * @param gridItemDrag Shared state ensuring at most one grid drags an item at a time.
 * @param onItemMoved Called with the old and new model indices when the user drops an item in a new slot.
 */
@Composable
internal fun Modifier.reorderGridItems(
    itemCount: Int,
    isRtl: Boolean,
    reorderState: GridItemsReorderState,
    interactionState: ListInteractionState,
    gridItemDrag: GridItemDragState,
    onItemMoved: (from: Int, to: Int) -> Unit,
): Modifier {
    val owner = remember { Any() }
    val haptic = LocalHapticFeedback.current
    val spacingPx = with(LocalDensity.current) { AcornTheme.layout.space.static25.toPx() }
    val currentOnItemMoved by rememberUpdatedState(onItemMoved)
    return this.pointerInput(itemCount, isRtl, spacingPx, interactionState, gridItemDrag) {
        val session =
            GridItemDragSession(
                owner = owner,
                reorderState = reorderState,
                interactionState = interactionState,
                gridItemDrag = gridItemDrag,
                haptic = haptic,
                onItemMoved = { from, to -> currentOnItemMoved(from, to) },
            )
        try {
            detectDragGesturesAfterLongPress(
                onDragStart = { startOffset ->
                    session.start(
                        startOffset = startOffset,
                        rowWidth = size.width.toFloat(),
                        itemCount = itemCount,
                        spacingPx = spacingPx,
                        isRtl = isRtl,
                    )
                },
                onDrag = { change, dragAmount ->
                    if (session.drag(change.position, dragAmount.x, viewConfiguration.touchSlop)) {
                        change.consume()
                    }
                },
                onDragEnd = session::end,
                onDragCancel = session::cancel,
            )
        } finally {
            session.cancel()
        }
    }
}

private class GridItemDragSession(
    private val owner: Any,
    private val reorderState: GridItemsReorderState,
    private val interactionState: ListInteractionState,
    private val gridItemDrag: GridItemDragState,
    private val haptic: HapticFeedback,
    private val onItemMoved: (from: Int, to: Int) -> Unit,
) {
    private var started = false
    private var pressOffset = Offset.Zero

    fun start(
        startOffset: Offset,
        rowWidth: Float,
        itemCount: Int,
        spacingPx: Float,
        isRtl: Boolean,
    ) {
        if (!canStart(rowWidth, itemCount, spacingPx) || !gridItemDrag.tryAcquire(owner)) return
        started = true
        pressOffset = startOffset
        reorderState.start(
            pressX = startOffset.x,
            rowWidth = rowWidth,
            spacing = spacingPx,
            itemCount = itemCount,
            isRtl = isRtl,
        )
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun drag(position: Offset, deltaX: Float, touchSlop: Float): Boolean {
        if (!started) return false
        val previousLine = reorderState.line
        val reachedTouchSlop = (position - pressOffset).getDistance() >= touchSlop
        reorderState.dragBy(deltaX = deltaX, reachedTouchSlop = reachedTouchSlop)
        val currentLine = reorderState.line
        if (currentLine != null && currentLine != previousLine) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        return true
    }

    fun end() {
        if (!started) return
        started = false
        val from = reorderState.from
        val to = reorderState.line
        reorderState.reset()
        gridItemDrag.release(owner)
        if (from != null && to != null && from != to) {
            onItemMoved(from, to)
        }
    }

    fun cancel() {
        if (!started) return
        started = false
        reorderState.reset()
        gridItemDrag.release(owner)
    }

    private fun canStart(rowWidth: Float, itemCount: Int, spacingPx: Float): Boolean {
        if (itemCount < 2 || interactionState.draggedItem != InteractionState.List.None) return false
        val itemWidth = (rowWidth - (itemCount - 1) * spacingPx) / itemCount
        return itemWidth > 0f && itemWidth + spacingPx > 0f
    }
}

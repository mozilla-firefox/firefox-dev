/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.menu.ui.customize

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import mozilla.components.compose.base.text.Text
import mozilla.components.compose.base.theme.AcornTheme
import mozilla.components.compose.menu.data.BannerMenuItem
import mozilla.components.compose.menu.data.MenuItem
import mozilla.components.compose.menu.data.MenuItemTitle
import mozilla.components.compose.menu.data.StandardMenuItem
import mozilla.components.compose.menu.ui.MenuGridItem
import mozilla.components.compose.menu.ui.MenuItemIconRes
import mozilla.components.compose.menu.ui.MenuItemState
import mozilla.components.compose.menu.ui.displayedInGrid
import mozilla.components.compose.menu.ui.getGridItemShape
import mozilla.components.compose.menu.ui.menuGridGroupSemantics
import mozilla.components.compose.menu.ui.utils.DRAGGED_GROUP_ALPHA
import mozilla.components.ui.icons.R as iconsR

/** Test tag of the vertical line showing where a dragged grid item is dropped. */
internal const val GRID_DROP_LINE_TAG = "grid_drop_line"

/**
 * Display a grid of [MenuItem]s using [MenuGridItem].
 *
 * @param items The list of [MenuItem]s to display. Items without an icon and [BannerMenuItem]s, which need the full
 *   width of the menu, are not shown.
 * @param modifier The modifier to apply to this layout.
 * @param contentAlpha Alpha applied to content.
 * @param showTitles Whether to show the titles of the items.
 * @param onItemMoved Called with the old and new indices when the user reorders an item in place, or `null` when the
 *   items cannot be reordered.
 * @param dragState State of dragging the groups of the screen, or `null` when dragging is not enabled.
 */
@Composable
internal fun CustomizeMenuGridContainer(
    items: List<MenuItem>,
    modifier: Modifier = Modifier,
    contentAlpha: Float = 1f,
    showTitles: Boolean = true,
    onItemMoved: ((from: Int, to: Int) -> Unit)? = null,
    dragState: CustomizeMenuDragState<*>? = null,
) {
    val displayedItems = remember(items) { items.displayedInGrid() }
    val gridItemDrag = dragState?.gridItemDrag
    val canReorder =
        onItemMoved != null &&
            dragState != null &&
            gridItemDrag != null &&
            displayedItems.size >= 2 &&
            displayedItems.size == items.size

    if (!canReorder) {
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .menuGridGroupSemantics(displayedItems.size),
            horizontalArrangement = Arrangement.spacedBy(AcornTheme.layout.space.static25),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            displayedItems.forEachIndexed { index, item ->
                GridItem(
                    item = item,
                    index = index,
                    showTitles = showTitles,
                    shape = getGridItemShape(index, displayedItems.size),
                    modifier = Modifier.weight(1f).fillMaxHeight().alpha(contentAlpha),
                )
            }
        }
        return
    }

    ReorderableMenuGridContainer(
        displayedItems = displayedItems,
        modifier = modifier,
        contentAlpha = contentAlpha,
        showTitles = showTitles,
        dragState = dragState,
        gridItemDrag = gridItemDrag,
        onItemMoved = onItemMoved,
    )
}

@Composable
private fun ReorderableMenuGridContainer(
    displayedItems: List<MenuItem>,
    modifier: Modifier,
    contentAlpha: Float,
    showTitles: Boolean,
    dragState: CustomizeMenuDragState<*>,
    gridItemDrag: GridItemDragState,
    onItemMoved: (from: Int, to: Int) -> Unit,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reorderState = remember { GridItemsReorderState() }
    var pendingMove by remember { mutableStateOf<PendingGridItemMove?>(null) }
    val currentItems =
        pendingMove
            ?.takeIf { it.sourceItems === displayedItems }
            ?.let { move ->
                displayedItems.toMutableList().apply { add(move.to, removeAt(move.from)) }
            } ?: displayedItems
    LaunchedEffect(pendingMove) {
        if (pendingMove != null) {
            pendingMove = null
        }
    }
    val draggedFrom = reorderState.from

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .reorderGridItems(
                    itemCount = currentItems.size,
                    isRtl = isRtl,
                    reorderState = reorderState,
                    interactionState = dragState.interactionState,
                    gridItemDrag = gridItemDrag,
                    onItemMoved = { from, to ->
                        pendingMove = PendingGridItemMove(displayedItems, from, to)
                        onItemMoved(from, to)
                    },
                )
    ) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .then(if (draggedFrom == null) Modifier.clip(MaterialTheme.shapes.extraLarge) else Modifier)
                    .menuGridGroupSemantics(currentItems.size),
            horizontalArrangement = Arrangement.spacedBy(AcornTheme.layout.space.static25),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (draggedFrom == null) {
                AllGridItems(
                    items = currentItems,
                    showTitles = showTitles,
                    contentAlpha = contentAlpha,
                )
            } else {
                RemainingGridItems(
                    items = currentItems,
                    draggedFrom = draggedFrom,
                    dropLine = reorderState.line,
                    showTitles = showTitles,
                    contentAlpha = contentAlpha,
                )
            }
        }

        val draggedItem = draggedFrom?.let { currentItems.getOrNull(it) }
        if (draggedFrom != null && draggedItem != null) {
            DraggedGridItemOverlay(
                item = draggedItem,
                index = draggedFrom,
                showTitles = showTitles,
                reorderState = reorderState,
            )
        }
    }
}

@Composable
private fun RowScope.AllGridItems(
    items: List<MenuItem>,
    showTitles: Boolean,
    contentAlpha: Float,
) {
    items.forEachIndexed { index, item ->
        GridItem(
            item = item,
            index = index,
            showTitles = showTitles,
            shape = getGridItemShape(index, items.size),
            modifier = Modifier.weight(1f).fillMaxHeight().alpha(contentAlpha),
        )
    }
}

@Composable
private fun RowScope.RemainingGridItems(
    items: List<MenuItem>,
    draggedFrom: Int,
    dropLine: Int?,
    showTitles: Boolean,
    contentAlpha: Float,
) {
    val otherCount = items.size - 1
    var otherIndex = 0
    items.forEachIndexed { index, item ->
        if (index == draggedFrom) return@forEachIndexed
        if (dropLine == otherIndex) {
            GridDropLine()
        }
        GridItem(
            item = item,
            index = otherIndex,
            showTitles = showTitles,
            shape = getGridItemShape(otherIndex, otherCount),
            modifier = Modifier.weight(1f).fillMaxHeight().alpha(contentAlpha),
        )
        otherIndex++
    }
    if (dropLine == otherCount) {
        GridDropLine()
    }
}

@Composable
private fun BoxScope.DraggedGridItemOverlay(
    item: MenuItem,
    index: Int,
    showTitles: Boolean,
    reorderState: GridItemsReorderState,
) {
    Box(
        modifier =
            Modifier.matchParentSize().layout { measurable, constraints ->
                val widthPx = reorderState.itemWidth.roundToInt().coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minWidth = widthPx, maxWidth = widthPx))
                val layoutWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width
                layout(layoutWidth, placeable.height) {
                    placeable.place(x = reorderState.draggedLeft.roundToInt(), y = 0)
                }
            }
    ) {
        GridItem(
            item = item,
            index = index,
            showTitles = showTitles,
            shape = getGridItemShape(0, 1),
            modifier = Modifier.fillMaxSize().alpha(DRAGGED_GROUP_ALPHA),
        )
    }
}

private class PendingGridItemMove(
    val sourceItems: List<MenuItem>,
    val from: Int,
    val to: Int,
)

@Composable
private fun GridItem(
    item: MenuItem,
    index: Int,
    showTitles: Boolean,
    shape: Shape,
    modifier: Modifier = Modifier,
) {
    val icon = item.icon ?: return

    MenuGridItem(
        title = if (showTitles) item.title.text else null,
        icon = icon,
        onClickEvent = null,
        onInteraction = {},
        modifier = modifier,
        contentDescription = item.contentDescription ?: if (showTitles) null else item.title.text,
        index = index,
        state = item.state,
        showContainer = true,
        shape = shape,
    )
}

@Composable
private fun GridDropLine(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.tertiary
    val lineThickness = AcornTheme.layout.border.heaviest
    val verticalInset = AcornTheme.layout.space.static100
    Spacer(
        modifier =
            modifier.testTag(GRID_DROP_LINE_TAG).width(lineThickness).fillMaxHeight().drawBehind {
                val x = size.width / 2f
                val inset = verticalInset.toPx()
                drawLine(
                    color = color,
                    start = Offset(x, inset),
                    end = Offset(x, (size.height - inset).coerceAtLeast(inset)),
                    strokeWidth = lineThickness.roundToPx().toFloat(),
                    cap = StrokeCap.Round,
                )
            }
    )
}

@PreviewLightDark
@Composable
private fun MenuGridContainerPreview() = AcornTheme {
    CustomizeMenuGridContainer(
        items =
            listOf(
                StandardMenuItem(
                    title = MenuItemTitle(Text.String("Back")),
                    contentDescription = Text.String("Back"),
                    icon = MenuItemIconRes(iconsR.drawable.mozac_ic_back_24),
                    state = MenuItemState.DISABLED,
                ),
                StandardMenuItem(
                    title = MenuItemTitle(Text.String("Forward")),
                    contentDescription = Text.String("Forward"),
                    icon = MenuItemIconRes(iconsR.drawable.mozac_ic_forward_24),
                    state = MenuItemState.DISABLED,
                ),
                StandardMenuItem(
                    title = MenuItemTitle(Text.String("Share")),
                    contentDescription = Text.String("Share"),
                    icon = MenuItemIconRes(iconsR.drawable.mozac_ic_share_android_24),
                ),
                StandardMenuItem(
                    title = MenuItemTitle(Text.String("Refresh")),
                    contentDescription = Text.String("Refresh"),
                    icon = MenuItemIconRes(iconsR.drawable.mozac_ic_arrow_clockwise_24),
                ),
            ),
        showTitles = false,
    )
}

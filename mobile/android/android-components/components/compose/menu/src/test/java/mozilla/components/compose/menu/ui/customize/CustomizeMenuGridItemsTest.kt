/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.menu.ui.customize

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.compose.base.text.Text
import mozilla.components.compose.base.theme.AcornTheme
import mozilla.components.compose.menu.R
import mozilla.components.compose.menu.data.MenuItemTitle
import mozilla.components.compose.menu.data.MenuItemsGroup
import mozilla.components.compose.menu.data.StandardMenuItem
import mozilla.components.compose.menu.store.CustomizableMenuAction
import mozilla.components.compose.menu.store.CustomizableMenuAction.GroupItemMoved
import mozilla.components.compose.menu.store.CustomizableMenuState
import mozilla.components.compose.menu.store.CustomizableMenuStore
import mozilla.components.compose.menu.ui.MenuItemIconRes
import mozilla.components.lib.state.Middleware
import mozilla.components.support.test.robolectric.testContext
import mozilla.components.ui.icons.R as iconsR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CustomizeMenuGridItemsTest {
    @get:Rule val composeTestRule = createComposeRule()

    private val moveDown = testContext.getString(R.string.mozac_menu_customize_move_down)
    private val hide = testContext.getString(R.string.mozac_menu_customize_hide)
    private val hapticFeedback = RecordingHapticFeedback()

    @Test
    fun `WHEN a grid item is long pressed and dragged over the next ones THEN it is moved after them`() {
        val store = setContent(screenState())

        longPressAndDrag(name = "A", to = { cellBoundsOf("C").centerRight })

        assertEquals(listOf("B", "C", "A", "D"), gridItems(store, "grid1"))
    }

    @Test
    fun `WHEN a grid item is long pressed and dragged backwards over the previous ones THEN it is moved before them`() {
        val store = setContent(screenState())

        longPressAndDrag(name = "D", to = { cellBoundsOf("B").centerLeft })

        assertEquals(listOf("A", "D", "B", "C"), gridItems(store, "grid1"))
    }

    @Test
    fun `WHEN a grid item is dragged and put back at its place THEN nothing is dispatched`() {
        val actions = mutableListOf<CustomizableMenuAction>()
        val store =
            setContent(
                screenState(),
                middleware =
                    listOf { _, next, action ->
                        actions += action
                        next(action)
                    },
            )
        val originalPos = cellBoundsOf("B").center

        longPressAndMove(name = "B", to = { cellBoundsOf("C").centerRight })
        moveTo { originalPos }
        release()

        assertEquals(listOf("A", "B", "C", "D"), gridItems(store, "grid1"))
        assertTrue(actions.filterIsInstance<GroupItemMoved>().isEmpty())
    }

    @Test
    fun `WHEN a grid item is dragged past the start or end of the row THEN it becomes first or last`() {
        val store = setContent(screenState())
        val rowLeft = cellBoundsOf("A").left
        val rowRight = cellBoundsOf("D").right

        longPressAndDrag(name = "A", to = { Offset(rowRight + 500f, cellBoundsOf("D").center.y) })
        assertEquals(listOf("B", "C", "D", "A"), gridItems(store, "grid1"))

        longPressAndDrag(name = "A", to = { Offset(rowLeft - 500f, cellBoundsOf("B").center.y) })
        assertEquals(listOf("A", "B", "C", "D"), gridItems(store, "grid1"))
    }

    @Test
    fun `WHEN a grid item is dragged THEN it is not in the row AND the other items widen to fill the row`() {
        setContent(screenState())
        val rowLeft = cellBoundsOf("A").left
        val rowRight = cellBoundsOf("D").right
        val widthBefore = cellBoundsOf("B").width

        longPressItem("A")

        val aParent = checkNotNull(itemCellNode("A").parent)
        val bParent = checkNotNull(itemCellNode("B").parent)
        assertFalse(SemanticsProperties.CollectionInfo in aParent.config)
        assertTrue(SemanticsProperties.CollectionInfo in bParent.config)
        assertEquals(rowLeft, cellBoundsOf("B").left, 1f)
        assertEquals(rowRight, cellBoundsOf("D").right, 1f)
        assertTrue(cellBoundsOf("B").width > widthBefore)
        assertTrue(cellBoundsOf("C").width > widthBefore)
        assertTrue(cellBoundsOf("D").width > widthBefore)
        assertEquals(cellBoundsOf("B").width, cellBoundsOf("C").width, 1f)
        assertEquals(cellBoundsOf("C").width, cellBoundsOf("D").width, 1f)

        release()
    }

    @Test
    fun `WHEN a grid item is picked up and dragged THEN the drop line appears once moved, sits between the target items, and returns where it was when dragged back`() {
        setContent(screenState())
        val originalCenter = cellBoundsOf("B").center

        longPressItem("B")

        composeTestRule.onNodeWithTag(GRID_DROP_LINE_TAG, useUnmergedTree = true).assertDoesNotExist()

        moveTo { cellBoundsOf("C").centerRight }

        val lineBetweenCAndD = dropLineBounds()
        assertTrue(cellBoundsOf("C").right <= lineBetweenCAndD.left + 1f)
        assertTrue(lineBetweenCAndD.right <= cellBoundsOf("D").left + 1f)

        moveTo { originalCenter }

        val lineBetweenAAndC = dropLineBounds()
        assertTrue(cellBoundsOf("A").right <= lineBetweenAAndC.left + 1f)
        assertTrue(lineBetweenAAndC.right <= cellBoundsOf("C").left + 1f)

        release()
    }

    @Test
    fun `WHEN a dragged grid item is let go THEN on the next frame all items have equal widths in the new order AND no drop line is left`() {
        val store = setContent(screenState())
        val widthBefore = cellBoundsOf("A").width

        longPressAndMove(name = "A", to = { cellBoundsOf("C").centerRight })
        composeTestRule.mainClock.autoAdvance = false

        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.mainClock.advanceTimeByFrame()

        assertEquals(listOf("B", "C", "A", "D"), gridItems(store, "grid1"))
        composeTestRule.onNodeWithTag(GRID_DROP_LINE_TAG, useUnmergedTree = true).assertDoesNotExist()
        val b = cellBoundsOf("B")
        val c = cellBoundsOf("C")
        val a = cellBoundsOf("A")
        val d = cellBoundsOf("D")
        assertTrue(b.right < c.left && c.right < a.left && a.right < d.left)
        assertEquals(widthBefore, b.width, 1f)
        assertEquals(widthBefore, c.width, 1f)
        assertEquals(widthBefore, a.width, 1f)
        assertEquals(widthBefore, d.width, 1f)
    }

    @Test
    fun `WHEN a grid item is dragged vertically after a long press THEN no section moves`() {
        val state = screenState()
        val store = setContent(state)

        longPressAndDrag(name = "A", to = { Offset(cellBoundsOf("A").center.x, boundsOf("Middle").bottom) })

        assertEquals(state, store.state)
    }

    @Test
    fun `GIVEN a one-item grid WHEN it is long pressed and dragged vertically THEN the section moves`() {
        val store = setContent(screenState())

        longPressAndDrag(name = "Solo", to = { boundsOf("Top").topCenter })

        assertEquals(listOf("single", "Top", "grid1", "Middle", "grid2"), shownIds(store))
    }

    @Test
    fun `GIVEN a hidden grid WHEN it is long pressed and dragged vertically THEN the section moves`() {
        val store = setContent(screenState())
        scrollToSection("H1")

        longPressAndDrag(name = "H1", to = { boundsOf("Solo").topCenter })

        assertTrue("hiddenGrid" in shownIds(store))
        assertTrue("hiddenGrid" !in hiddenIds(store))
    }

    @Test
    fun `WHEN a grid section is dragged by its handle THEN the section moves`() {
        val store = setContent(screenState())

        dragByHandle(name = "A", to = { boundsOf("Top").topCenter })

        assertEquals(listOf("grid1", "Top", "Middle", "grid2", "single"), shownIds(store))
    }

    @Test
    fun `WHEN a section is moved after reordering grid items THEN the grid keeps its new item order`() {
        val store = setContent(screenState())

        longPressAndDrag(name = "A", to = { cellBoundsOf("C").centerRight })
        assertEquals(listOf("B", "C", "A", "D"), gridItems(store, "grid1"))

        dragByHandle(name = "B", to = { boundsOf("Middle").bottomCenter })

        assertEquals(listOf("Top", "Middle", "grid1", "grid2", "single"), shownIds(store))
        assertEquals(listOf("B", "C", "A", "D"), gridItems(store, "grid1"))
    }

    @Test
    fun `WHEN the gesture dragging a grid item is cancelled THEN the items keep their order`() {
        val state = screenState()
        val store = setContent(state)

        longPressAndMove(name = "A", to = { cellBoundsOf("C").centerRight })
        cancelGesture()

        assertEquals(state, store.state)
        composeTestRule.onNodeWithTag(GRID_DROP_LINE_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `WHEN a grid item is picked up and dragged across slots THEN the user feels the pickup and each drop line change only`() {
        setContent(screenState())
        val aStart = cellBoundsOf("A").center

        longPressItem("A")
        assertEquals(listOf(HapticFeedbackType.LongPress), hapticFeedback.performed)

        // Move vertically past touchSlop so the drop line appears at slot 0 without moving horizontally.
        composeTestRule.onRoot().performTouchInput { moveBy(Offset(0f, viewConfiguration.touchSlop + 5f)) }
        composeTestRule.waitForIdle()
        assertEquals(2, hapticFeedback.performed.size)

        // Small horizontal move that stays in slot 0 should not fire another haptic.
        composeTestRule.onRoot().performTouchInput { moveBy(Offset(5f, 0f)) }
        composeTestRule.waitForIdle()
        assertEquals(2, hapticFeedback.performed.size)

        // Cross into slot 1 (between B and C).
        moveTo { Offset(cellBoundsOf("B").right, aStart.y) }
        assertEquals(3, hapticFeedback.performed.size)

        // Small move staying in slot 1 should not fire another haptic.
        composeTestRule.onRoot().performTouchInput { moveBy(Offset(5f, 0f)) }
        composeTestRule.waitForIdle()
        assertEquals(3, hapticFeedback.performed.size)

        // Cross into slot 2 (between C and D).
        moveTo { Offset(cellBoundsOf("C").right, aStart.y) }
        assertEquals(4, hapticFeedback.performed.size)

        release()
    }

    @Test
    fun `GIVEN right-to-left layout WHEN the first item is dragged left and the last item is dragged right THEN they move past the items they crossed`() {
        val store = setContent(screenState(), layoutDirection = LayoutDirection.Rtl)

        longPressAndDrag(name = "A", to = { cellBoundsOf("C").centerLeft })
        assertEquals(listOf("B", "C", "A", "D"), gridItems(store, "grid1"))

        longPressAndDrag(name = "D", to = { cellBoundsOf("C").centerRight })
        assertEquals(listOf("B", "D", "C", "A"), gridItems(store, "grid1"))
    }

    @Test
    fun `GIVEN a grid item is held WHEN a second finger drags another section handle THEN no section moves`() {
        val state = screenState()
        val store = setContent(state)

        longPressItem("A")

        val handle = handleOf("Top")
        val target = boundsOf("Middle").bottomCenter
        composeTestRule.onRoot().performTouchInput {
            down(1, handle)
            moveBy(1, Offset(0f, viewConfiguration.touchSlop * 3))
            moveTo(1, target)
            up(1)
        }
        composeTestRule.waitForIdle()
        release()

        assertEquals(state, store.state)
    }

    @Test
    fun `GIVEN a grid item is held WHEN a second finger long presses a section handle THEN no actions sheet is shown`() {
        setContent(screenState())

        longPressItem("A")

        val handle = handleOf("Top")
        composeTestRule.onRoot().performTouchInput {
            down(1, handle)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis * 2)
            move()
            up(1)
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(moveDown).assertDoesNotExist()
        composeTestRule.onNodeWithText(hide).assertDoesNotExist()
        release()
    }

    @Test
    fun `GIVEN a grid item is held WHEN a second finger long presses and drags a one-item grid section THEN no section moves`() {
        val state = screenState()
        val store = setContent(state)

        longPressItem("A")

        val solo = boundsOf("Solo").center
        val top = boundsOf("Top").topCenter
        composeTestRule.onRoot().performTouchInput {
            down(1, solo)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis * 2)
            move()
            moveTo(1, top)
            up(1)
        }
        composeTestRule.waitForIdle()
        release()

        assertEquals(state, store.state)
    }

    @Test
    fun `GIVEN a grid item is held WHEN a second finger scrolls the list away from the grid THEN the list does not scroll`() {
        setContent(screenState(extraShownRows = 12))
        assertEquals(0f, scrolledByValue())

        longPressItem("A")

        val awayFromGrid = boundsOf("Middle").center
        composeTestRule.onRoot().performTouchInput {
            down(1, awayFromGrid)
            moveBy(1, Offset(0f, -viewConfiguration.touchSlop * 20))
            up(1)
        }
        composeTestRule.waitForIdle()

        assertEquals(0f, scrolledByValue())
        release()
    }

    @Test
    fun `GIVEN an item is held in one grid WHEN a second finger long presses and lifts an item of another grid THEN section drags and scrolling remain blocked`() {
        val state = screenState(extraShownRows = 12)
        val store = setContent(state)
        assertEquals(0f, scrolledByValue())

        longPressItem("A")

        val secondGridStart = cellBoundsOf("W").center
        val secondGridEnd = cellBoundsOf("Y").centerRight
        composeTestRule.onRoot().performTouchInput {
            down(1, secondGridStart)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis * 2)
            move()
            moveTo(1, secondGridEnd)
            up(1)
        }
        composeTestRule.waitForIdle()
        assertEquals(listOf("W", "X", "Y", "Z"), gridItems(store, "grid2"))

        val handle = handleOf("Top")
        val target = boundsOf("Middle").bottomCenter
        composeTestRule.onRoot().performTouchInput {
            down(1, handle)
            moveBy(1, Offset(0f, viewConfiguration.touchSlop * 3))
            moveTo(1, target)
            up(1)
        }
        composeTestRule.waitForIdle()
        assertEquals(shownIds(CustomizableMenuStore(state)), shownIds(store))

        val awayFromGrid = boundsOf("Middle").center
        composeTestRule.onRoot().performTouchInput {
            down(1, awayFromGrid)
            moveBy(1, Offset(0f, -viewConfiguration.touchSlop * 20))
            up(1)
        }
        composeTestRule.waitForIdle()
        assertEquals(0f, scrolledByValue())

        release()
    }

    @Test
    fun `GIVEN a section is being dragged WHEN a second finger long presses and drags a grid item THEN the grid items do not move`() {
        val store = setContent(screenState())
        pickUpByHandle("Top")

        val start = cellBoundsOf("A").center
        val end = cellBoundsOf("D").centerRight
        composeTestRule.onRoot().performTouchInput {
            down(1, start)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis * 2)
            move()
            moveTo(1, end)
            up(1)
        }
        composeTestRule.waitForIdle()
        release()

        assertEquals(listOf("A", "B", "C", "D"), gridItems(store, "grid1"))
    }

    private fun setContent(
        state: CustomizableMenuState,
        middleware: List<Middleware<CustomizableMenuState, CustomizableMenuAction>> = emptyList(),
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ): CustomizableMenuStore {
        val store = CustomizableMenuStore(initialState = state, middleware = middleware)
        composeTestRule.setContent {
            AcornTheme {
                CompositionLocalProvider(
                    LocalHapticFeedback provides hapticFeedback,
                    LocalLayoutDirection provides layoutDirection,
                ) {
                    CustomizeMenuContent(store = store)
                }
            }
        }
        return store
    }

    private fun screenState(extraShownRows: Int = 0) =
        CustomizableMenuState(
            menuGroups =
                listOf(
                    row("Top"),
                    grid("grid1", "A", "B", "C", "D"),
                    row("Middle"),
                    grid("grid2", "W", "X", "Y", "Z"),
                    grid("single", "Solo"),
                ) + List(extraShownRows) { row("Extra $it") } + listOf(grid("hiddenGrid", "H1", "H2")),
            hiddenGroupIds = setOf("hiddenGrid"),
        )

    private fun itemCellNode(name: String) =
        checkNotNull(composeTestRule.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode().parent)

    private fun cellBoundsOf(name: String) = itemCellNode(name).boundsInRoot

    private fun boundsOf(text: String) =
        composeTestRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun dropLineBounds() =
        composeTestRule.onNodeWithTag(GRID_DROP_LINE_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun scrollToSection(itemName: String) {
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(itemName, substring = true))
        composeTestRule.waitForIdle()
    }

    private fun longPressItem(name: String) {
        val from = boundsOf(name).center
        composeTestRule.onRoot().performTouchInput {
            down(from)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis * 2)
            move()
        }
        composeTestRule.waitForIdle()
    }

    private fun longPressAndDrag(name: String, to: () -> Offset) {
        longPressAndMove(name, to)
        release()
    }

    private fun longPressAndMove(name: String, to: () -> Offset) {
        longPressItem(name)
        moveTo(to)
    }

    private fun moveTo(to: () -> Offset) {
        var from = Offset.Zero
        composeTestRule.onRoot().performTouchInput { from = checkNotNull(currentPosition()) }
        val steps = 10
        val step = (to() - from) / steps.toFloat()
        repeat(steps) {
            composeTestRule.onRoot().performTouchInput { moveBy(step) }
            composeTestRule.waitForIdle()
        }
    }

    private fun release() {
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    private fun cancelGesture() {
        composeTestRule.onRoot().performTouchInput { cancel() }
        composeTestRule.waitForIdle()
    }

    private fun dragByHandle(name: String, to: () -> Offset) {
        pickUpByHandle(name)
        moveTo(to)
        release()
    }

    private fun pickUpByHandle(name: String) {
        val from = handleOf(name)
        composeTestRule.onRoot().performTouchInput {
            down(from)
            moveBy(Offset(0f, viewConfiguration.touchSlop * 3))
        }
        composeTestRule.waitForIdle()
    }

    private fun handleOf(name: String): Offset {
        val listBounds = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot
        val distanceFromEnd = with(composeTestRule.density) { 30.dp.toPx() }
        return Offset(listBounds.right - distanceFromEnd, boundsOf(name).center.y)
    }

    private fun scrolledByValue() =
        composeTestRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))[0]
            .fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
            .value()

    private fun shownIds(store: CustomizableMenuStore) =
        store.state.menuGroups.map { it.id }.filterNot { it in store.state.hiddenGroupIds }

    private fun hiddenIds(store: CustomizableMenuStore) =
        store.state.menuGroups.map { it.id }.filter { it in store.state.hiddenGroupIds }

    private fun gridItems(store: CustomizableMenuStore, groupId: String) =
        (store.state.menuGroups.first { it.id == groupId } as MenuItemsGroup.Grid).items.map {
            (it.title.text as Text.String).value
        }

    private fun row(title: String) =
        MenuItemsGroup.Row(
            id = title,
            items =
                listOf(
                    StandardMenuItem(
                        title = MenuItemTitle(Text.String(title)),
                        icon = MenuItemIconRes(iconsR.drawable.mozac_ic_settings_24),
                    )
                ),
        )

    private fun grid(id: String, vararg titles: String) =
        MenuItemsGroup.Grid(
            id = id,
            items =
                titles.map { title ->
                    StandardMenuItem(
                        title = MenuItemTitle(Text.String(title)),
                        icon = MenuItemIconRes(iconsR.drawable.mozac_ic_settings_24),
                    )
                },
        )

    private class RecordingHapticFeedback : HapticFeedback {
        val performed = mutableListOf<HapticFeedbackType>()

        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            performed += hapticFeedbackType
        }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.browser.toolbar

import android.R as androidR
import android.view.View
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.roundToIntRect
import mozilla.components.compose.browser.toolbar.concept.Action.ActionButtonRes
import mozilla.components.compose.browser.toolbar.store.BrowserDisplayToolbarAction.BrowserActionsEndUpdated
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarAction.EnterEditMode
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarAction.ExitEditMode
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarInteraction.BrowserToolbarEvent
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarState
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarStore
import mozilla.components.compose.browser.toolbar.store.DisplayState
import mozilla.components.ui.icons.R as iconsR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class BrowserToolbarAnchorsTest {

    @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val menuAction = action(anchorKey = "menu")
    private val store =
        BrowserToolbarStore(
            BrowserToolbarState(
                displayState =
                    DisplayState(
                        browserActionsEnd =
                            listOf(menuAction, action(description = R.string.mozac_browser_toolbar_search_hint))
                    )
            )
        )
    private lateinit var anchors: BrowserToolbarAnchors
    private var isToolbarPlaced by mutableStateOf(true)

    @Test
    fun `WHEN an action has an anchor key THEN its bounds are reported in window coordinates`() {
        setToolbar()

        val menuBounds = boundsOf("menu")!!
        assertEquals(buttonBounds(MENU_DESCRIPTION), menuBounds)
        // The full button, not only its icon.
        assertEquals(with(density) { 48.dp.roundToPx() }, menuBounds.width)
        assertEquals(with(density) { 48.dp.roundToPx() }, menuBounds.height)
        // The host is offset in the window, so the root and window coordinates differ and the test cannot pass by
        // comparing the wrong ones.
        val node = composeTestRule.onNodeWithContentDescription(MENU_DESCRIPTION).fetchSemanticsNode()
        assertNotEquals(Offset.Zero, rootOffsetInWindow(node))
    }

    @Test
    fun `WHEN no action has the key THEN no bounds are reported`() {
        setToolbar()

        assertNull(boundsOf("unknown"))
    }

    @Test
    fun `WHEN the action is removed THEN no bounds are reported`() {
        setToolbar()

        store.dispatch(BrowserActionsEndUpdated(emptyList()))

        assertNull(boundsOf("menu"))
        assertFalse(anchors.isRegistered("menu"))
    }

    @Test
    fun `WHEN entering edit mode THEN no bounds are reported until exiting it`() {
        setToolbar()

        store.dispatch(EnterEditMode(isPrivate = false))
        assertNull(boundsOf("menu"))
        assertFalse(anchors.isRegistered("menu"))

        store.dispatch(ExitEditMode)
        assertEquals(buttonBounds(MENU_DESCRIPTION), boundsOf("menu"))
        assertTrue(anchors.isRegistered("menu"))
    }

    @Test
    fun `WHEN the toolbar has no anchors THEN an action with an anchor key is still shown`() {
        setContent { BrowserToolbar(store = store) }

        composeTestRule.onNodeWithContentDescription(MENU_DESCRIPTION).assertExists()
    }

    @Test
    fun `WHEN the toolbar is composed but not placed THEN no bounds are reported until it is placed again`() {
        setUnplaceableToolbar()
        assertNotNull(boundsOf("menu"))

        isToolbarPlaced = false
        composeTestRule.waitForIdle()
        assertNull(boundsOf("menu"))
        assertFalse(anchors.isRegistered("menu"))

        isToolbarPlaced = true
        composeTestRule.waitForIdle()
        assertEquals(buttonBounds(MENU_DESCRIPTION), boundsOf("menu"))
        assertTrue(anchors.isRegistered("menu"))
    }

    @Test
    fun `WHEN the anchor key changes while the toolbar is not placed THEN the new key is reported once placed`() {
        setUnplaceableToolbar()
        isToolbarPlaced = false
        composeTestRule.waitForIdle()

        store.dispatch(BrowserActionsEndUpdated(listOf(menuAction.copy(anchorKey = "other"))))
        composeTestRule.waitForIdle()
        assertNull(boundsOf("menu"))
        assertNull(boundsOf("other"))
        assertFalse(anchors.isRegistered("menu"))
        assertFalse(anchors.isRegistered("other"))

        isToolbarPlaced = true
        composeTestRule.waitForIdle()
        assertNull(boundsOf("menu"))
        assertEquals(buttonBounds(MENU_DESCRIPTION), boundsOf("other"))
        assertFalse(anchors.isRegistered("menu"))
        assertTrue(anchors.isRegistered("other"))
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp")
    fun `WHEN the window is wide THEN the bounds are those of the button, not of the toolbar`() {
        // Same as RB: the menu is the last of the browser actions at the end.
        val menuLastStore =
            BrowserToolbarStore(
                BrowserToolbarState(
                    displayState =
                        DisplayState(
                            browserActionsEnd =
                                listOf(action(description = R.string.mozac_browser_toolbar_search_hint), menuAction)
                        )
                )
            )
        var rootBounds = IntRect.Zero
        var padding = 0
        setContent {
            anchors = rememberBrowserToolbarAnchors()
            padding = with(LocalDensity.current) { WIDE_WINDOW_TOOLBAR_PADDING.roundToPx() }
            Box(Modifier.onGloballyPositioned { rootBounds = it.boundsInWindow().roundToIntRect() }) {
                BrowserToolbar(store = menuLastStore, anchors = anchors)
            }
        }

        val menuBounds = boundsOf("menu")!!
        assertEquals(buttonBounds(MENU_DESCRIPTION), menuBounds)
        // The end inset is only the >= 600dp horizontal padding of FullDisplayToolbar: it adds no end padding after
        // the last of the browser actions at the end, and ActionContainer adds none.
        assertEquals(padding, rootBounds.right - menuBounds.right)
    }

    @Test
    fun `WHEN the anchor key of an action changes THEN the bounds are reported under the new key`() {
        setToolbar()

        store.dispatch(BrowserActionsEndUpdated(listOf(menuAction.copy(anchorKey = "other"))))

        assertNull(boundsOf("menu"))
        assertEquals(buttonBounds(MENU_DESCRIPTION), boundsOf("other"))
    }

    @Test
    fun `WHEN unregistering the coordinates of a replaced registration THEN the current ones are kept`() {
        val first = mutableStateOf<LayoutCoordinates?>(null)
        val second = mutableStateOf<LayoutCoordinates?>(null)
        setContent {
            Box(Modifier.offset(10.dp, 20.dp).size(30.dp).onGloballyPositioned { first.value = it })
            Box(Modifier.offset(50.dp, 60.dp).size(40.dp).onGloballyPositioned { second.value = it })
        }
        val anchors = BrowserToolbarAnchors()

        anchors.register("k", first.value!!)
        anchors.register("k", second.value!!)
        anchors.unregister("k", first.value!!)

        val secondBounds = IntRect(second.value!!.positionInWindow().round(), second.value!!.size)
        assertNotEquals(IntRect(first.value!!.positionInWindow().round(), first.value!!.size), secondBounds)
        assertEquals(secondBounds, anchors.boundsInWindow("k"))

        anchors.unregister("k", second.value!!)
        assertNull(anchors.boundsInWindow("k"))
    }

    @Test
    fun `WHEN the navigation bar has anchors THEN it reports the bounds of the action with a key`() {
        setContent {
            anchors = rememberBrowserToolbarAnchors()
            NavigationBar(actions = listOf(menuAction), anchors = anchors, onInteraction = {})
        }

        assertEquals(buttonBounds(MENU_DESCRIPTION), boundsOf("menu"))
    }

    private val density
        get() = Density(composeTestRule.activity)

    private fun setToolbar() {
        setContent {
            anchors = rememberBrowserToolbarAnchors()
            BrowserToolbar(store = store, anchors = anchors)
        }
    }

    private fun setUnplaceableToolbar() {
        setContent {
            anchors = rememberBrowserToolbarAnchors()
            Layout(content = { BrowserToolbar(store = store, anchors = anchors) }) { measurables, constraints ->
                val placeables = measurables.map { it.measure(constraints) }
                layout(constraints.maxWidth, placeables.maxOf { it.height }) {
                    if (isToolbarPlaced) placeables.forEach { it.place(0, 0) }
                }
            }
        }
    }

    /** Sets [content] in a host offset inside the window, so the root and the window coordinates differ. */
    private fun setContent(content: @Composable () -> Unit) {
        composeTestRule.activity
            .findViewById<View>(androidR.id.content)
            .setPadding(HOST_OFFSET_PX, HOST_OFFSET_PX * 2, 0, 0)
        composeTestRule.setContent(content)
        composeTestRule.waitForIdle()
    }

    private fun boundsOf(anchorKey: String): IntRect? {
        composeTestRule.waitForIdle()
        return anchors.boundsInWindow(anchorKey)
    }

    /**
     * The bounds of the whole button, including its minimum touch target, in window coordinates: the semantics node is
     * the icon, only its touch bounds cover the button, and those are in root coordinates.
     */
    private fun buttonBounds(description: String): IntRect {
        val node = composeTestRule.onNodeWithContentDescription(description).fetchSemanticsNode()
        return node.touchBoundsInRoot.roundToIntRect().translate(rootOffsetInWindow(node).round())
    }

    private fun rootOffsetInWindow(node: SemanticsNode): Offset =
        node.layoutInfo.coordinates.let { it.positionInWindow() - it.positionInRoot() }

    private fun action(
        @StringRes description: Int = R.string.mozac_clear_button_description,
        anchorKey: String? = null,
    ): ActionButtonRes =
        ActionButtonRes(
            drawableResId = iconsR.drawable.mozac_ic_more_vertical_round_24,
            contentDescription = description,
            onClick = object : BrowserToolbarEvent {},
            anchorKey = anchorKey,
        )

    private companion object {
        const val MENU_DESCRIPTION = "Clear"
        val WIDE_WINDOW_TOOLBAR_PADDING = 24.dp
        const val HOST_OFFSET_PX = 20
    }
}

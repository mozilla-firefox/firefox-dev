/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.browser.toolbar

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.UnplacedAwareModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.round

/**
 * The positions of the [Action.ActionButton]/[Action.ActionButtonRes] actions which have an `anchorKey`, shown by
 * [BrowserToolbar] or [NavigationBar], for showing content anchored to them, such as a menu anchored to the menu
 * button.
 *
 * The bounds are computed when [boundsInWindow] is called and are not observable: readers are only notified when an
 * action with a key appears, disappears or is replaced, not when it moves. Read it while positioning content whose
 * parent moves with the toolbar (for example a `Popup` inside the toolbar's container), or read it again when needed.
 * Keys must be unique among the shown actions; with duplicates, the last placed one is reported.
 */
@Stable
class BrowserToolbarAnchors {
    private val coordinates = mutableStateMapOf<String, LayoutCoordinates>()

    /** The bounds, in window coordinates, of the shown action with [anchorKey], or null if there is none. */
    fun boundsInWindow(anchorKey: String): IntRect? =
        coordinates[anchorKey]?.takeIf { it.isAttached }?.let { IntRect(it.positionInWindow().round(), it.size) }

    @VisibleForTesting internal fun isRegistered(anchorKey: String): Boolean = anchorKey in coordinates

    internal fun register(anchorKey: String, layoutCoordinates: LayoutCoordinates) {
        if (coordinates[anchorKey] !== layoutCoordinates) coordinates[anchorKey] = layoutCoordinates
    }

    internal fun unregister(anchorKey: String, layoutCoordinates: LayoutCoordinates) {
        if (coordinates[anchorKey] === layoutCoordinates) coordinates.remove(anchorKey)
    }
}

/** Remembers a [BrowserToolbarAnchors] for passing to [BrowserToolbar]. */
@Composable fun rememberBrowserToolbarAnchors(): BrowserToolbarAnchors = remember { BrowserToolbarAnchors() }

internal val LocalBrowserToolbarAnchors = staticCompositionLocalOf<BrowserToolbarAnchors?> { null }

/** Registers the element in [anchors] under [anchorKey] while it is placed. */
internal fun Modifier.browserToolbarAnchor(anchors: BrowserToolbarAnchors?, anchorKey: String?): Modifier =
    if (anchors == null || anchorKey == null) this else this then BrowserToolbarAnchorElement(anchors, anchorKey)

private data class BrowserToolbarAnchorElement(
    val anchors: BrowserToolbarAnchors,
    val anchorKey: String,
) : ModifierNodeElement<BrowserToolbarAnchorNode>() {
    override fun create() = BrowserToolbarAnchorNode(anchors, anchorKey)

    override fun update(node: BrowserToolbarAnchorNode) = node.update(anchors, anchorKey)

    override fun InspectorInfo.inspectableProperties() {
        name = "browserToolbarAnchor"
        properties["anchorKey"] = anchorKey
    }
}

private class BrowserToolbarAnchorNode(
    var anchors: BrowserToolbarAnchors,
    var anchorKey: String,
) : Modifier.Node(), LayoutAwareModifierNode, UnplacedAwareModifierNode {
    private var coordinates: LayoutCoordinates? = null
    private var isPlaced = false

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        isPlaced = true
        anchors.register(anchorKey, coordinates)
    }

    // Composed but no longer placed (e.g. BrowserChromeHost hiding the bars in fullscreen): report nothing until
    // placed again.
    override fun onUnplaced() {
        unregister()
        isPlaced = false
    }

    override fun onDetach() {
        unregister()
        isPlaced = false
        coordinates = null
    }

    fun update(anchors: BrowserToolbarAnchors, anchorKey: String) {
        if (anchors === this.anchors && anchorKey == this.anchorKey) return
        unregister()
        this.anchors = anchors
        this.anchorKey = anchorKey
        // Re-registered on the next onPlaced; if the element is currently placed, register it now.
        if (isPlaced) coordinates?.takeIf { it.isAttached }?.let { anchors.register(anchorKey, it) }
    }

    private fun unregister() {
        coordinates?.let { anchors.unregister(anchorKey, it) }
    }
}

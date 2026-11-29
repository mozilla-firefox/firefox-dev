/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.Flow
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineView
import mozilla.components.concept.engine.InputResultDetail

/**
 * State of the web content shown by [WebContent], shared with its parents, such as browser chrome hosts, to follow the
 * scrolling of the web content and configure how the dynamic toolbar overlaps it. Pass it to a single [WebContent] at a
 * time.
 *
 * @param engineView The [EngineView] rendering the web content.
 */
@Stable
class WebContentState(internal val engineView: EngineView) {
    private var dynamicToolbarMaxHeight = -1
    private var verticalClipping = 0

    /** Vertical scroll deltas of the web content. */
    val verticalScrollDelta: Flow<Float>
        get() = engineView.verticalScrollDelta

    /**
     * How the web content handled the last touch. Read it when handling input: composition is not notified of changes.
     */
    fun getInputResultDetail(): InputResultDetail = engineView.getInputResultDetail()

    /** Whether the web content can scroll up. Read it when handling input: composition is not notified of changes. */
    fun canScrollVerticallyUp(): Boolean = engineView.canScrollVerticallyUp()

    /** Whether the web content can scroll down. Read it when handling input: composition is not notified of changes. */
    fun canScrollVerticallyDown(): Boolean = engineView.canScrollVerticallyDown()

    /**
     * Sets the maximum height of the dynamic toolbar, see [EngineView.setDynamicToolbarMaxHeight]. This resets the
     * vertical clipping to 0.
     */
    fun setDynamicToolbarMaxHeight(height: Int) {
        if (height == dynamicToolbarMaxHeight) return
        dynamicToolbarMaxHeight = height
        verticalClipping = 0
        engineView.setDynamicToolbarMaxHeight(height)
    }

    /** Sets how much of the web content the dynamic toolbar covers, see [EngineView.setVerticalClipping]. */
    fun setVerticalClipping(clippingHeight: Int) {
        if (clippingHeight == verticalClipping) return
        verticalClipping = clippingHeight
        engineView.setVerticalClipping(clippingHeight)
    }
}

/** Creates and remembers a [WebContentState] with an [EngineView] created by [engine]. */
@Composable
fun rememberWebContentState(engine: Engine): WebContentState {
    val context = LocalContext.current
    return remember(engine, context) { WebContentState(engine.createView(context)) }
}

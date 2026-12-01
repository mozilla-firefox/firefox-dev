/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.content.Context
import android.graphics.Bitmap
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.view.OnApplyWindowInsetsListener as CoreOnApplyWindowInsetsListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import mozilla.components.browser.state.state.EngineState
import mozilla.components.browser.state.state.createTab
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView
import mozilla.components.concept.engine.selection.SelectionActionDelegate
import mozilla.components.support.test.mock

/** A tab on [url] with an engine session, so that `WebContent` renders it. */
internal fun createTabOn(url: String, id: String, private: Boolean = false) =
    createTab(url, id = id, private = private).copy(engineState = EngineState(engineSession = mock()))

internal class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
    private val registry = LifecycleRegistry(this).apply { currentState = initialState }
    override val lifecycle: Lifecycle = registry

    var currentState: Lifecycle.State
        get() = registry.currentState
        set(value) {
            registry.currentState = value
        }
}

internal class RecordingEngineView(context: Context) : FrameLayout(context), EngineView {
    override val verticalScrollPosition: Flow<Float> = emptyFlow()
    override val verticalScrollDelta: Flow<Float> = emptyFlow()
    override var selectionActionDelegate: SelectionActionDelegate? = null
    val calls = mutableListOf<String>()
    val renderedSessions = mutableListOf<EngineSession>()
    var touches = 0

    /** The callbacks of all [captureThumbnail] calls in order. */
    val captureRequests = mutableListOf<(Bitmap?) -> Unit>()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        touches++
        return super.dispatchTouchEvent(ev)
    }

    override fun render(session: EngineSession) {
        calls.add("render")
        renderedSessions.add(session)
    }

    override fun release() {
        calls.add("release")
    }

    override fun captureThumbnail(onFinish: (Bitmap?) -> Unit) {
        captureRequests.add(onFinish)
    }

    override fun setVerticalClipping(clippingHeight: Int) = Unit

    override fun setDynamicToolbarMaxHeight(height: Int) = Unit

    override fun setActivityContext(context: Context?) = Unit

    override fun addWindowInsetsListener(key: String, listener: CoreOnApplyWindowInsetsListener?) = Unit

    override fun removeWindowInsetsListener(key: String) = Unit
}

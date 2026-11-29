/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import android.content.Context
import android.graphics.Bitmap
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.view.OnApplyWindowInsetsListener as CoreOnApplyWindowInsetsListener
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView
import mozilla.components.concept.engine.INPUT_HANDLED
import mozilla.components.concept.engine.INPUT_HANDLED_CONTENT
import mozilla.components.concept.engine.INPUT_UNHANDLED
import mozilla.components.concept.engine.InputResultDetail
import mozilla.components.concept.engine.selection.SelectionActionDelegate

private const val SCROLL_DIRECTION_TOP = 1 shl 0
private const val SCROLL_DIRECTION_BOTTOM = 1 shl 2
private const val SCROLL_DIRECTIONS_VERTICAL = SCROLL_DIRECTION_TOP or SCROLL_DIRECTION_BOTTOM

internal fun handledScrollableResult(rootWillNotScroll: Boolean = false): InputResultDetail =
    InputResultDetail.newInstance()
        .copy(
            inputResult = INPUT_HANDLED,
            scrollDirections = SCROLL_DIRECTIONS_VERTICAL,
            rootWillNotScroll = rootWillNotScroll,
        )

internal fun handledNotScrollableResult(): InputResultDetail =
    InputResultDetail.newInstance().copy(inputResult = INPUT_HANDLED, scrollDirections = 0)

internal fun handledContentResult(): InputResultDetail =
    InputResultDetail.newInstance()
        .copy(inputResult = INPUT_HANDLED_CONTENT, scrollDirections = SCROLL_DIRECTIONS_VERTICAL)

internal fun unhandledResult(): InputResultDetail =
    InputResultDetail.newInstance().copy(inputResult = INPUT_UNHANDLED, scrollDirections = 0)

internal fun unknownResult(): InputResultDetail = InputResultDetail.newInstance()

internal class FakeEngineView(context: Context) : FrameLayout(context), EngineView {
    override val verticalScrollPosition: Flow<Float> = emptyFlow()
    override val verticalScrollDelta = MutableSharedFlow<Float>(extraBufferCapacity = 64)
    override var selectionActionDelegate: SelectionActionDelegate? = null

    var canScrollUp = true
    var canScrollDown = true
    @JvmField var inputResultDetail: InputResultDetail = handledScrollableResult()
    var onTouch: ((MotionEvent) -> Unit)? = null

    val maxHeightCalls = mutableListOf<Int>()
    val verticalClippingCalls = mutableListOf<Int>()
    val syncCalls = mutableListOf<SyncCall>()
    val touchActions = mutableListOf<Int>()

    override fun canScrollVerticallyUp(): Boolean = canScrollUp

    override fun canScrollVerticallyDown(): Boolean = canScrollDown

    override fun getInputResultDetail(): InputResultDetail = inputResultDetail

    override fun setDynamicToolbarMaxHeight(height: Int) {
        maxHeightCalls.add(height)
        syncCalls.add(SyncCall.MaxHeight(height))
    }

    override fun setVerticalClipping(clippingHeight: Int) {
        verticalClippingCalls.add(clippingHeight)
        syncCalls.add(SyncCall.Clipping(clippingHeight))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        touchActions.add(event.actionMasked)
        onTouch?.invoke(event)
        return true
    }

    override fun render(session: EngineSession) = Unit

    override fun release() = Unit

    override fun captureThumbnail(onFinish: (Bitmap?) -> Unit) = Unit

    override fun setActivityContext(context: Context?) = Unit

    override fun addWindowInsetsListener(key: String, listener: CoreOnApplyWindowInsetsListener?) = Unit

    override fun removeWindowInsetsListener(key: String) = Unit

    sealed interface SyncCall {
        data class MaxHeight(val height: Int) : SyncCall

        data class Clipping(val clipping: Int) : SyncCall
    }
}

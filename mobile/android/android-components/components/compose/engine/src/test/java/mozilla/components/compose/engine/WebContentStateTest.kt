/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.content.Context
import android.graphics.Bitmap
import android.widget.FrameLayout
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.view.OnApplyWindowInsetsListener as CoreOnApplyWindowInsetsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView
import mozilla.components.concept.engine.INPUT_HANDLED
import mozilla.components.concept.engine.InputResultDetail
import mozilla.components.concept.engine.selection.SelectionActionDelegate
import mozilla.components.support.test.any
import mozilla.components.support.test.mock
import mozilla.components.support.test.nullable
import mozilla.components.support.test.robolectric.testContext
import mozilla.components.support.test.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

@RunWith(AndroidJUnit4::class)
class WebContentStateTest {

    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `WebContent shows the view of its state again after leaving and reentering composition`() {
        val view = TestEngineView(testContext)
        val state = WebContentState(view)
        var showWebContent by mutableStateOf(true)
        composeRule.setContent {
            if (showWebContent) {
                WebContent(state, BrowserStore(), Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        assertTrue(view.isAttachedToWindow)

        showWebContent = false
        composeRule.waitForIdle()
        assertFalse(view.isAttachedToWindow)

        showWebContent = true
        composeRule.waitForIdle()
        assertTrue(view.isAttachedToWindow)
    }

    @Test
    fun `rememberWebContentState creates one view across recompositions`() {
        val engine = engineCreatingTestViews()
        var recompositions by mutableIntStateOf(0)
        val states = mutableListOf<WebContentState>()
        composeRule.setContent {
            val state = rememberWebContentState(engine)
            SideEffect { states.add(state) }
            recompositions.let { WebContent(state, BrowserStore(), Target.SelectedTab) }
        }
        composeRule.waitForIdle()

        recompositions++
        composeRule.waitForIdle()

        assertEquals(2, states.size)
        assertSame(states[0], states[1])
        verify(engine, times(1)).createView(any(), nullable())
    }

    @Test
    fun `WebContent with an engine shows a view created by that engine`() {
        val engine = engineCreatingTestViews()
        composeRule.setContent { WebContent(engine, BrowserStore(), Target.SelectedTab) }
        composeRule.waitForIdle()

        verify(engine, times(1)).createView(any(), nullable())
    }

    @Test
    fun `unchanged values are not sent to the view again`() {
        val view = TestEngineView(testContext)
        val state = WebContentState(view)

        state.setDynamicToolbarMaxHeight(250)
        state.setVerticalClipping(-50)
        state.setDynamicToolbarMaxHeight(250)
        state.setVerticalClipping(-50)

        assertEquals(listOf("maxHeight 250", "clipping -50"), view.calls)
    }

    @Test
    fun `a new max height sends the same clipping again since the view resets it`() {
        val view = TestEngineView(testContext)
        val state = WebContentState(view)

        state.setDynamicToolbarMaxHeight(250)
        state.setVerticalClipping(-50)
        state.setDynamicToolbarMaxHeight(500)
        state.setVerticalClipping(-50)

        assertEquals(listOf("maxHeight 250", "clipping -50", "maxHeight 500", "clipping -50"), view.calls)
    }

    @Test
    fun `scroll position and input results are read from the view`() {
        val handled = InputResultDetail.newInstance().copy(inputResult = INPUT_HANDLED)
        val view =
            TestEngineView(testContext).apply {
                canScrollUp = false
                canScrollDown = false
                inputResultDetail = handled
            }
        val state = WebContentState(view)

        assertFalse(state.canScrollVerticallyUp())
        assertFalse(state.canScrollVerticallyDown())
        assertEquals(handled, state.getInputResultDetail())
    }

    private fun engineCreatingTestViews(): Engine {
        val engine: Engine = mock()
        whenever(engine.createView(any(), nullable())).thenAnswer { invocation ->
            TestEngineView(invocation.getArgument(0))
        }
        return engine
    }

    private class TestEngineView(context: Context) : FrameLayout(context), EngineView {
        override val verticalScrollPosition: Flow<Float> = emptyFlow()
        override val verticalScrollDelta: Flow<Float> = emptyFlow()
        override var selectionActionDelegate: SelectionActionDelegate? = null
        var canScrollUp = true
        var canScrollDown = true
        @JvmField var inputResultDetail: InputResultDetail = InputResultDetail.newInstance()
        val calls = mutableListOf<String>()

        override fun canScrollVerticallyUp(): Boolean = canScrollUp

        override fun canScrollVerticallyDown(): Boolean = canScrollDown

        override fun getInputResultDetail(): InputResultDetail = inputResultDetail

        override fun render(session: EngineSession) = Unit

        override fun release() = Unit

        override fun captureThumbnail(onFinish: (Bitmap?) -> Unit) = Unit

        override fun setVerticalClipping(clippingHeight: Int) {
            calls.add("clipping $clippingHeight")
        }

        override fun setDynamicToolbarMaxHeight(height: Int) {
            calls.add("maxHeight $height")
        }

        override fun setActivityContext(context: Context?) = Unit

        override fun addWindowInsetsListener(key: String, listener: CoreOnApplyWindowInsetsListener?) = Unit

        override fun removeWindowInsetsListener(key: String) = Unit
    }
}

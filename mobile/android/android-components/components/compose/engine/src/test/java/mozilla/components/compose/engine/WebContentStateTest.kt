/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.content.Context
import android.graphics.Bitmap
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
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
import mozilla.components.concept.engine.selection.SelectionActionDelegate
import mozilla.components.support.test.any
import mozilla.components.support.test.mock
import mozilla.components.support.test.nullable
import mozilla.components.support.test.whenever
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

@RunWith(AndroidJUnit4::class)
class WebContentStateTest {

    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `engineView is set on state while composed and cleared when removed`() {
        var createdView: TestEngineView? = null
        val engine: Engine = mock()
        whenever(engine.createView(any(), nullable())).thenAnswer { invocation ->
            TestEngineView(invocation.getArgument(0)).also { createdView = it }
        }
        val store = BrowserStore()
        val state = WebContentState()
        var showWebContent by mutableStateOf(true)

        composeRule.setContent {
            if (showWebContent) {
                WebContent(
                    engine = engine,
                    store = store,
                    target = Target.SelectedTab,
                    state = state,
                )
            }
        }

        composeRule.waitForIdle()
        assertSame(createdView, state.engineView)

        showWebContent = false
        composeRule.waitForIdle()
        assertNull(state.engineView)
    }

    @Test
    fun `swapping state clears previous state and populates new state without recreating view`() {
        var createdView: TestEngineView? = null
        val engine: Engine = mock()
        whenever(engine.createView(any(), nullable())).thenAnswer { invocation ->
            TestEngineView(invocation.getArgument(0)).also { createdView = it }
        }
        val store = BrowserStore()
        val stateA = WebContentState()
        val stateB = WebContentState()
        var activeState by mutableStateOf(stateA)

        composeRule.setContent {
            WebContent(
                engine = engine,
                store = store,
                target = Target.SelectedTab,
                state = activeState,
            )
        }

        composeRule.waitForIdle()
        assertSame(createdView, stateA.engineView)
        assertNull(stateB.engineView)

        activeState = stateB
        composeRule.waitForIdle()
        assertNull(stateA.engineView)
        assertSame(createdView, stateB.engineView)
        verify(engine, times(1)).createView(any(), nullable())
    }

    private class TestEngineView(context: Context) : FrameLayout(context), EngineView {
        override val verticalScrollPosition: Flow<Float> = emptyFlow()
        override val verticalScrollDelta: Flow<Float> = emptyFlow()
        override var selectionActionDelegate: SelectionActionDelegate? = null

        override fun render(session: EngineSession) = Unit

        override fun release() = Unit

        override fun captureThumbnail(onFinish: (Bitmap?) -> Unit) = Unit

        override fun setVerticalClipping(clippingHeight: Int) = Unit

        override fun setDynamicToolbarMaxHeight(height: Int) = Unit

        override fun setActivityContext(context: Context?) = Unit

        override fun addWindowInsetsListener(key: String, listener: CoreOnApplyWindowInsetsListener?) = Unit

        override fun removeWindowInsetsListener(key: String) = Unit
    }
}

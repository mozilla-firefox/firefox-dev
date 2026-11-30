/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.content.Context
import android.graphics.Bitmap
import android.widget.FrameLayout
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.view.OnApplyWindowInsetsListener as CoreOnApplyWindowInsetsListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import mozilla.components.browser.state.action.ContentAction
import mozilla.components.browser.state.action.CrashAction
import mozilla.components.browser.state.action.TabListAction
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.browser.state.state.EngineState
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView
import mozilla.components.concept.engine.selection.SelectionActionDelegate
import mozilla.components.support.test.mock
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebContentTest {

    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `a crashed tab releases the engine view`() {
        val engineSession: EngineSession = mock()
        val tab =
            createTab("https://example.org", id = "tab-1")
                .copy(engineState = EngineState(engineSession = engineSession))
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf("render"), view.calls)

        store.dispatch(CrashAction.SessionCrashedAction(tab.id))
        composeRule.waitForIdle()
        assertEquals(listOf("render", "release"), view.calls)
    }

    @Test
    fun `stopping the lifecycle releases the engine view and starting renders again`() {
        val engineSession: EngineSession = mock()
        val tab =
            createTab("https://example.org", id = "tab-1")
                .copy(engineState = EngineState(engineSession = engineSession))
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf("render"), view.calls)

        composeRule.runOnUiThread {
            lifecycleOwner.currentState = Lifecycle.State.CREATED
        }
        composeRule.waitForIdle()
        assertEquals(listOf("render", "release"), view.calls)

        composeRule.runOnUiThread {
            lifecycleOwner.currentState = Lifecycle.State.STARTED
        }
        composeRule.waitForIdle()
        assertEquals(listOf("render", "release", "render"), view.calls)
    }

    @Test
    fun `changing the tab title does not render the engine view again`() {
        val engineSession: EngineSession = mock()
        val tab =
            createTab("https://example.org", id = "tab-1")
                .copy(engineState = EngineState(engineSession = engineSession))
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf("render"), view.calls)

        store.dispatch(ContentAction.UpdateTitleAction(tab.id, "Example"))
        composeRule.waitForIdle()

        assertEquals(listOf("render"), view.calls)
    }

    @Test
    fun `switching the target to another tab renders the other tab`() {
        val session1: EngineSession = mock()
        val session2: EngineSession = mock()
        val tab1 =
            createTab("https://example.org/1", id = "tab-1").copy(engineState = EngineState(engineSession = session1))
        val tab2 =
            createTab("https://example.org/2", id = "tab-2").copy(engineState = EngineState(engineSession = session2))
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        var target by mutableStateOf<Target>(Target.Tab(tab1.id))

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, target)
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf(session1), view.renderedSessions)

        target = Target.Tab(tab2.id)
        composeRule.waitForIdle()

        assertEquals(listOf(session1, session2), view.renderedSessions)
    }

    @Test
    fun `stopping and starting the lifecycle releases and renders without recomposing`() {
        val engineSession: EngineSession = mock()
        val tab =
            createTab("https://example.org", id = "tab-1")
                .copy(engineState = EngineState(engineSession = engineSession))
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        // The window's recomposer is paused while stopped, so nothing may wait for a recomposition.
        composeRule.runOnUiThread {
            lifecycleOwner.currentState = Lifecycle.State.CREATED
            assertEquals(listOf("render", "release"), view.calls)

            lifecycleOwner.currentState = Lifecycle.State.STARTED
            assertEquals(listOf("render", "release", "render"), view.calls)
        }
    }

    @Test
    fun `composing below STARTED renders the tab once the lifecycle starts`() {
        val engineSession: EngineSession = mock()
        val tab =
            createTab("https://example.org", id = "tab-1")
                .copy(engineState = EngineState(engineSession = engineSession))
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf("release"), view.calls)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        assertEquals(listOf("release", "render"), view.calls)
        assertEquals(listOf(engineSession), view.renderedSessions)
    }

    @Test
    fun `starting the lifecycle renders the tab selected while stopped`() {
        val engineSession1: EngineSession = mock()
        val engineSession2: EngineSession = mock()
        val tab1 =
            createTab("https://example.org", id = "tab-1")
                .copy(engineState = EngineState(engineSession = engineSession1))
        val tab2 =
            createTab("https://example.com", id = "tab-2")
                .copy(engineState = EngineState(engineSession = engineSession2))
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnUiThread {
            lifecycleOwner.currentState = Lifecycle.State.CREATED
            store.dispatch(TabListAction.SelectTabAction(tab2.id))
            lifecycleOwner.currentState = Lifecycle.State.STARTED
            assertEquals(listOf(engineSession1, engineSession2), view.renderedSessions)
        }
        composeRule.waitForIdle()
        assertEquals(engineSession2, view.renderedSessions.last())
    }

    @Test
    fun `starting the lifecycle keeps a tab that crashed while stopped released`() {
        val engineSession: EngineSession = mock()
        val tab =
            createTab("https://example.org", id = "tab-1")
                .copy(engineState = EngineState(engineSession = engineSession))
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab)
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnUiThread {
            lifecycleOwner.currentState = Lifecycle.State.CREATED
            store.dispatch(CrashAction.SessionCrashedAction(tab.id))
            lifecycleOwner.currentState = Lifecycle.State.STARTED
        }
        composeRule.waitForIdle()
        assertEquals(listOf(engineSession), view.renderedSessions)
        assertEquals("release", view.calls.last())
    }

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply { currentState = initialState }
        override val lifecycle: Lifecycle = registry

        var currentState: Lifecycle.State
            get() = registry.currentState
            set(value) {
                registry.currentState = value
            }
    }

    private class RecordingEngineView(context: Context) : FrameLayout(context), EngineView {
        override val verticalScrollPosition: Flow<Float> = emptyFlow()
        override val verticalScrollDelta: Flow<Float> = emptyFlow()
        override var selectionActionDelegate: SelectionActionDelegate? = null
        val calls = mutableListOf<String>()
        val renderedSessions = mutableListOf<EngineSession>()

        override fun render(session: EngineSession) {
            calls.add("render")
            renderedSessions.add(session)
        }

        override fun release() {
            calls.add("release")
        }

        override fun captureThumbnail(onFinish: (Bitmap?) -> Unit) = Unit

        override fun setVerticalClipping(clippingHeight: Int) = Unit

        override fun setDynamicToolbarMaxHeight(height: Int) = Unit

        override fun setActivityContext(context: Context?) = Unit

        override fun addWindowInsetsListener(key: String, listener: CoreOnApplyWindowInsetsListener?) = Unit

        override fun removeWindowInsetsListener(key: String) = Unit
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.filterNotNull
import mozilla.components.browser.state.action.BrowserAction
import mozilla.components.browser.state.action.ContentAction
import mozilla.components.browser.state.action.CrashAction
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.action.LastAccessAction
import mozilla.components.browser.state.action.TabListAction
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.selector.findTab
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.browser.state.state.EngineState
import mozilla.components.browser.state.state.SessionState
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.utils.ABOUT_HOME_URL
import mozilla.components.lib.state.Middleware
import mozilla.components.support.test.any
import mozilla.components.support.test.mock
import mozilla.components.support.test.robolectric.testContext
import mozilla.components.support.test.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
class WebContentTest {

    @get:Rule val composeRule = createComposeRule()

    private companion object {
        const val PAGE_TAG = "page"
    }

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
    fun `rendering a tab updates its lastAccess timestamp`() {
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

        val updatedTab = store.state.findTab(tab.id)!!
        assertTrue(updatedTab.lastAccess > 0L)
        assertEquals(0L, updatedTab.lastVisibleAt)
    }

    @Test
    fun `switching target to another tab stamps the previous tab lastVisibleAt`() {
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
        assertEquals(0L, store.state.findTab(tab1.id)!!.lastVisibleAt)

        target = Target.Tab(tab2.id)
        composeRule.waitForIdle()

        assertTrue(store.state.findTab(tab1.id)!!.lastVisibleAt > 0L)
        assertTrue(store.state.findTab(tab2.id)!!.lastAccess > 0L)
        assertEquals(0L, store.state.findTab(tab2.id)!!.lastVisibleAt)
    }

    @Test
    fun `stopping the lifecycle stamps lastVisibleAt`() {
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
        assertEquals(0L, store.state.findTab(tab.id)!!.lastVisibleAt)

        composeRule.runOnUiThread {
            lifecycleOwner.currentState = Lifecycle.State.CREATED
        }
        composeRule.waitForIdle()

        assertTrue(store.state.findTab(tab.id)!!.lastVisibleAt > 0L)
    }

    @Test
    fun `recomposing for the same tab does not stamp lastVisibleAt`() {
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

        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        composeRule.waitForIdle()

        assertEquals(listOf("render", "render"), view.calls)
        assertEquals(0L, store.state.findTab(tab.id)!!.lastVisibleAt)
    }

    @Test
    fun `an internal page is shown over the engine view for a matching url`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PAGE_TAG).assertExists()
        assertEquals(listOf("render"), view.calls)
    }

    @Test
    fun `no internal page is shown for other urls`() {
        val tab = createTabOn("about:blank", id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PAGE_TAG).assertDoesNotExist()
    }

    @Test
    fun `the internal page follows url changes without rendering again`() {
        val tab = createTabOn("https://example.org", id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PAGE_TAG).assertDoesNotExist()
        val lastAccess = store.state.findTab(tab.id)!!.lastAccess

        store.dispatch(ContentAction.UpdateUrlAction(tab.id, ABOUT_HOME_URL))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PAGE_TAG).assertExists()

        store.dispatch(ContentAction.UpdateUrlAction(tab.id, "https://example.org"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PAGE_TAG).assertDoesNotExist()

        assertEquals(listOf("render"), view.calls)
        assertEquals(lastAccess, store.state.findTab(tab.id)!!.lastAccess)
        assertEquals(0L, store.state.findTab(tab.id)!!.lastVisibleAt)
    }

    @Test
    fun `the internal page gets the current tab when switching between tabs on the same url`() {
        val tab1 = createTabOn(ABOUT_HOME_URL, id = "tab-1")
        val tab2 = createTabOn(ABOUT_HOME_URL, id = "tab-2", private = true)
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val pageTabs = mutableListOf<SessionState>()

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages =
                        mapOf(
                            ABOUT_HOME_URL to
                                { pageTab ->
                                    pageTabs.add(pageTab)
                                    TestPage()
                                }
                        ),
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(tab1.id, pageTabs.last().id)

        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.waitForIdle()

        assertEquals(tab2.id, pageTabs.last().id)
        assertTrue(pageTabs.last().content.private)
    }

    @Test
    fun `no internal page is shown for a crashed tab`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PAGE_TAG).assertExists()

        store.dispatch(CrashAction.SessionCrashedAction(tab.id))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PAGE_TAG).assertDoesNotExist()
    }

    @Test
    fun `the covered engine view is hidden from accessibility and focus until the page goes away`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val initialAccessibility = view.importantForAccessibility
        val initialFocusability = view.descendantFocusability

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, view.importantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, view.descendantFocusability)

        store.dispatch(ContentAction.UpdateUrlAction(tab.id, "https://example.org"))
        composeRule.waitForIdle()

        assertEquals(initialAccessibility, view.importantForAccessibility)
        assertEquals(initialFocusability, view.descendantFocusability)
    }

    @Test
    fun `touches on an internal page do not reach the engine view`() {
        val tab = createTabOn("https://example.org", id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onRoot().performTouchInput { click() }
        composeRule.waitForIdle()
        assertTrue(view.touches > 0)

        store.dispatch(ContentAction.UpdateUrlAction(tab.id, ABOUT_HOME_URL))
        composeRule.waitForIdle()
        val touchesBefore = view.touches

        composeRule.onNodeWithTag(PAGE_TAG).performTouchInput { click() }
        composeRule.waitForIdle()

        assertFalse(view.touches > touchesBefore)
    }

    @Test
    fun `showing an internal page clears focus inside the engine view`() {
        val tab = createTabOn("https://example.org", id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val child = View(testContext).apply { isFocusableInTouchMode = true }
        view.addView(child)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { child.requestFocus() }
        composeRule.waitForIdle()
        assertTrue(child.hasFocus())

        store.dispatch(ContentAction.UpdateUrlAction(tab.id, ABOUT_HOME_URL))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PAGE_TAG).assertExists()
        assertFalse(child.hasFocus())
    }

    @Test
    fun `switching to a tab without an internal page restores the engine view`() {
        val tab1 = createTabOn(ABOUT_HOME_URL, id = "tab-1")
        val tab2 = createTabOn("https://example.org", id = "tab-2")
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val initialAccessibility = view.importantForAccessibility
        val initialFocusability = view.descendantFocusability

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    WebContentState(view),
                    store,
                    Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PAGE_TAG).assertExists()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, view.importantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, view.descendantFocusability)

        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PAGE_TAG).assertDoesNotExist()
        assertEquals(initialAccessibility, view.importantForAccessibility)
        assertEquals(initialFocusability, view.descendantFocusability)
    }

    @Test
    fun `the engine overload shows internal pages`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "tab-1")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val engine: Engine = mock()
        whenever(engine.createView(any(), any())).thenReturn(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(
                    engine = engine,
                    store = store,
                    target = Target.SelectedTab,
                    internalPages = mapOf(ABOUT_HOME_URL to { _ -> TestPage() }),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PAGE_TAG).assertExists()
        assertEquals(listOf("render"), view.calls)
    }

    @Test
    fun `capturing the web content returns the bitmap of the shown tab`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        val results = mutableListOf<Pair<String?, Bitmap?>>()
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }
        assertTrue(results.isEmpty())
        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)

        assertEquals(listOf<Pair<String?, Bitmap?>>("a" to bitmap), results)
    }

    @Test
    fun `a capture finishing after switching tabs gets no bitmap`() {
        val tab1 = createTabOn("https://a.example", id = "a")
        val tab2 = createTabOn("https://b.example", id = "b")
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        val results = mutableListOf<Pair<String?, Bitmap?>>()

        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }
        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.waitForIdle()
        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))

        assertEquals(listOf<Pair<String?, Bitmap?>>("a" to null), results)
    }

    @Test
    fun `capturing without a tab captures nothing`() {
        val store = BrowserStore(BrowserState())
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        val results = mutableListOf<Pair<String?, Bitmap?>>()

        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertEquals(listOf<Pair<String?, Bitmap?>>(null to null), results)
        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    fun `a capture finishing after a new load or a reload gets no bitmap`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        composeRule.waitForIdle()
        val results = mutableListOf<Pair<String?, Bitmap?>>()
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }
        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, true))
        store.dispatch(ContentAction.UpdateUrlAction(tab.id, "https://b.example"))
        composeRule.waitForIdle()
        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)
        assertEquals(listOf<Pair<String?, Bitmap?>>("a" to null), results)

        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, false))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        composeRule.waitForIdle()
        results.clear()
        view.captureRequests.clear()
        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }
        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, true))
        composeRule.waitForIdle()
        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)
        assertEquals(listOf<Pair<String?, Bitmap?>>("a" to null), results)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `an internal page that did not report its content ready is not captured`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> TestPage() }))
        composeRule.onRoot().captureToImage()
        val results = mutableListOf<Pair<String?, Bitmap?>>()

        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertEquals(listOf<Pair<String?, Bitmap?>>("a" to null), results)
        assertTrue(view.captureRequests.isEmpty())
        assertNull(state.contentReady.value)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `an internal page that reported its content ready is captured`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }))
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        val results = mutableListOf<Pair<String?, Bitmap?>>()

        assertEquals("a", state.contentReady.value?.tabId)
        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertEquals(1, results.size)
        assertEquals("a", results[0].first)
        val bitmap = results[0].second!!
        assertTrue(bitmap.width > 0 && bitmap.height > 0)
        assertEquals(Color.Red.toArgb(), bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `content ready requests before a frame give one new value`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        var pageScope: InternalPageScope? = null
        val values = mutableListOf<ReadyContent>()
        setContent(
            state,
            store,
            mapOf<String, InternalPage>(
                ABOUT_HOME_URL to
                    { _ ->
                        pageScope = this
                        TestPage()
                    }
            ),
        ) {
            LaunchedEffect(Unit) { state.contentReady.filterNotNull().collect { values.add(it) } }
        }
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertTrue(values.isEmpty())

        val page = pageScope!!
        composeRule.runOnUiThread {
            page.onContentReady()
            page.onContentReady()
        }
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertEquals(1, values.size)

        composeRule.runOnUiThread { page.onContentReady() }
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertEquals(2, values.size)
    }

    @Test
    fun `web content is ready once its tab loaded and painted`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        assertNull(state.contentReady.value)

        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, false))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        composeRule.waitForIdle()

        assertEquals("a", state.contentReady.value?.tabId)
    }

    @Test
    fun `web content is not ready after switching from a loading tab to a loaded tab`() {
        val tab1 = createTabOn("https://a.example", id = "a")
        val tab2 = createTabOn("https://b.example", id = "b")
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        store.dispatch(ContentAction.UpdateLoadingStateAction(tab1.id, true))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab2.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        assertNull(state.contentReady.value)

        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.waitForIdle()

        assertNull(state.contentReady.value)
    }

    @Test
    fun `web content that is loaded when first composed is ready`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)

        setContent(state, store)

        assertEquals("a", state.contentReady.value?.tabId)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `leaving an internal page makes its content not ready and captures the engine view`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }))
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertNotNull(state.contentReady.value)

        store.dispatch(ContentAction.UpdateUrlAction(tab.id, "https://a.example"))
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)
        state.captureThumbnail { _, _ -> }

        assertEquals(1, view.captureRequests.size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `replacing the internal page makes it not ready until it reports its content ready`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        var pages by mutableStateOf(mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }))
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides TestLifecycleOwner(Lifecycle.State.STARTED)) {
                WebContent(state, store, Target.SelectedTab, internalPages = pages)
            }
        }
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertNotNull(state.contentReady.value)

        pages = mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> TestPage() })
        composeRule.waitForIdle()
        composeRule.onRoot().captureToImage()
        val results = mutableListOf<Pair<String?, Bitmap?>>()
        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertNull(state.contentReady.value)
        assertEquals(listOf<Pair<String?, Bitmap?>>("a" to null), results)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `nothing is captured below STARTED even for a ready internal page`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }), lifecycleOwner)
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertNotNull(state.contentReady.value)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        val results = mutableListOf<Pair<String?, Bitmap?>>()
        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertEquals(listOf<Pair<String?, Bitmap?>>(null to null), results)
    }

    @Test
    fun `switching from an internal page to a web tab without an engine session captures nothing`() {
        val tab1 = createTabOn(ABOUT_HOME_URL, id = "a")
        val tab2 = createTab("https://b.example", id = "b")
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> TestPage() }))

        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.waitForIdle()
        val results = mutableListOf<Pair<String?, Bitmap?>>()
        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertEquals(listOf<Pair<String?, Bitmap?>>(null to null), results)
        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    fun `same-document url change keeps web readiness and paint reset clears it`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        val initialReady = state.contentReady.value
        assertNotNull(initialReady)
        assertTrue(state.isCurrent(initialReady!!))

        store.dispatch(ContentAction.UpdateUrlAction(tab.id, "https://a.example/step-2"))
        composeRule.waitForIdle()
        assertSame(initialReady, state.contentReady.value)
        assertTrue(state.isCurrent(initialReady))

        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, false))
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)
        assertFalse(state.isCurrent(initialReady))
    }

    @Test
    fun `a crashed loaded tab is not marked ready when composed`() {
        val tab =
            createTabOn("https://a.example", id = "a")
                .copy(engineState = EngineState(engineSession = mock(), crashed = true))
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)

        setContent(state, store)

        assertNull(state.contentReady.value)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `rebuilding the internal pages map with a new lambda instance reports ready again`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val firstPage = redPageLambda(1)
        var pages by mutableStateOf(mapOf(ABOUT_HOME_URL to firstPage))
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides TestLifecycleOwner(Lifecycle.State.STARTED)) {
                WebContent(state, store, Target.SelectedTab, internalPages = pages)
            }
        }
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        val firstReady = state.contentReady.value!!

        val secondPage = redPageLambda(2)
        assertNotSame(firstPage, secondPage)
        pages = mapOf(ABOUT_HOME_URL to secondPage)
        composeRule.waitForIdle()
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()

        val secondReady = state.contentReady.value
        assertNotNull(secondReady)
        assertNotSame(firstReady, secondReady)
        assertEquals("a", secondReady!!.tabId)
        assertTrue(state.isCurrent(secondReady))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `zero-size WebContent never draws an internal page ready`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides TestLifecycleOwner(Lifecycle.State.STARTED)) {
                Box(Modifier.size(100.dp)) {
                    WebContent(
                        state,
                        store,
                        Target.SelectedTab,
                        modifier = Modifier.size(0.dp),
                        internalPages = mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }),
                    )
                }
            }
        }
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()

        val results = mutableListOf<Pair<String?, Bitmap?>>()
        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertEquals(listOf<Pair<String?, Bitmap?>>("a" to null), results)
        assertNull(state.contentReady.value)
    }

    @Test
    fun `removing the internal page mapping over a loaded web tab marks it ready`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        var pages by mutableStateOf(mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> TestPage() }))
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides TestLifecycleOwner(Lifecycle.State.STARTED)) {
                WebContent(state, store, Target.SelectedTab, internalPages = pages)
            }
        }
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        pages = emptyMap()
        composeRule.waitForIdle()

        val ready = state.contentReady.value
        assertNotNull(ready)
        assertEquals("a", ready!!.tabId)
        assertTrue(state.isCurrent(ready))
    }

    @Test
    fun `the shown web tab losing its engine session captures nothing`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)

        store.dispatch(EngineAction.UnlinkEngineSessionAction(tab.id))
        composeRule.waitForIdle()
        val results = mutableListOf<Pair<String?, Bitmap?>>()
        state.captureThumbnail { tabId, captured -> results.add(tabId to captured) }

        assertEquals(listOf<Pair<String?, Bitmap?>>(null to null), results)
        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    fun `a loaded tab without an engine session is not ready until it loads after linking`() {
        val tab = createTab("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        assertNull(state.contentReady.value)

        store.dispatch(EngineAction.LinkEngineSessionAction(tab.id, mock()))
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, true))
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, false))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        composeRule.waitForIdle()
        assertEquals("a", state.contentReady.value?.tabId)
    }

    @Test
    fun `a tab crashing while CREATED is not ready once STARTED`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        setContent(state, store, lifecycleOwner = lifecycleOwner)
        assertNull(state.contentReady.value)

        store.dispatch(CrashAction.SessionCrashedAction(tab.id))
        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()

        assertNull(state.contentReady.value)
    }

    @Test
    fun `a loaded tab added after composing with an absent target becomes ready`() {
        val store = BrowserStore(BrowserState())
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides TestLifecycleOwner(Lifecycle.State.STARTED)) {
                WebContent(state, store, Target.Tab("a"))
            }
        }
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        val tab = createTabOn("https://a.example", id = "a")
        val loadedTab = tab.copy(content = tab.content.copy(firstContentfulPaint = true))
        store.dispatch(TabListAction.AddTabAction(loadedTab))
        composeRule.waitForIdle()

        val ready = state.contentReady.value
        assertNotNull(ready)
        assertEquals("a", ready!!.tabId)
        assertTrue(state.isCurrent(ready))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `switching from a ready internal page to a web tab renders and updates last access once`() {
        val tab1 = createTabOn(ABOUT_HOME_URL, id = "a")
        val webSession: EngineSession = mock()
        val tab2 = createTab("https://b.example", id = "b").copy(engineState = EngineState(engineSession = webSession))
        val lastAccessActions = mutableListOf<LastAccessAction.UpdateLastAccessAction>()
        val recordingMiddleware: Middleware<BrowserState, BrowserAction> = { _, next, action ->
            if (action is LastAccessAction.UpdateLastAccessAction) lastAccessActions.add(action)
            next(action)
        }
        val store =
            BrowserStore(
                BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id),
                middleware = listOf(recordingMiddleware),
            )
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }))
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertNotNull(state.contentReady.value)
        view.renderedSessions.clear()
        lastAccessActions.clear()

        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.waitForIdle()

        assertEquals(listOf(webSession), view.renderedSessions)
        assertEquals(listOf(tab2.id), lastAccessActions.map { it.tabId })
    }

    @Test
    fun `stopping clears web readiness and starting marks a loaded web tab ready again`() {
        val tab = createTabOn("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setContent(state, store, lifecycleOwner = lifecycleOwner)
        val firstReady = state.contentReady.value
        assertNotNull(firstReady)
        assertEquals("a", firstReady!!.tabId)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)
        assertFalse(state.isCurrent(firstReady))

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        val secondReady = state.contentReady.value
        assertNotNull(secondReady)
        assertNotSame(firstReady, secondReady)
        assertEquals("a", secondReady!!.tabId)
        assertTrue(state.isCurrent(secondReady))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `stopping invalidates a ready internal page without an engine session and starting marks it ready after draw`() {
        val tab = createTab(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }), lifecycleOwner)
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        val firstReady = state.contentReady.value
        assertNotNull(firstReady)
        assertEquals("a", firstReady!!.tabId)
        assertTrue(state.isCurrent(firstReady))

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()

        val secondReady = state.contentReady.value
        assertNotNull(secondReady)
        assertNotSame(firstReady, secondReady)
        assertEquals("a", secondReady!!.tabId)
        assertTrue(state.isCurrent(secondReady))
        assertFalse(state.isCurrent(firstReady))
    }

    @Test
    fun `a new tab linking and finishing load while CREATED becomes ready once STARTED`() {
        val tab = createTab("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        setContent(state, store, lifecycleOwner = lifecycleOwner)
        assertNull(state.contentReady.value)

        store.dispatch(EngineAction.LinkEngineSessionAction(tab.id, mock()))
        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, true))
        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, false))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()

        val ready = state.contentReady.value
        assertNotNull(ready)
        assertEquals("a", ready!!.tabId)
        assertTrue(state.isCurrent(ready))
    }

    @Test
    fun `a loaded tab selected while CREATED becomes ready once STARTED`() {
        val tab1 = createTabOn("https://a.example", id = "a")
        val tab2 = createTabOn("https://b.example", id = "b")
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab1.id, true))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab2.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setContent(state, store, lifecycleOwner = lifecycleOwner)
        assertEquals("a", state.contentReady.value?.tabId)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()

        val ready = state.contentReady.value
        assertNotNull(ready)
        assertEquals("b", ready!!.tabId)
        assertTrue(state.isCurrent(ready))
    }

    @Test
    fun `a loaded tab selected before the first start becomes ready once STARTED`() {
        val tab1 = createTabOn("https://a.example", id = "a")
        val tab2 = createTabOn("https://b.example", id = "b")
        val store = BrowserStore(BrowserState(tabs = listOf(tab1, tab2), selectedTabId = tab1.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab1.id, true))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab2.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        setContent(state, store, lifecycleOwner = lifecycleOwner)
        assertNull(state.contentReady.value)

        store.dispatch(TabListAction.SelectTabAction(tab2.id))
        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()

        val ready = state.contentReady.value
        assertNotNull(ready)
        assertEquals("b", ready!!.tabId)
        assertTrue(state.isCurrent(ready))
    }

    @Test
    fun `a restored session with stale paint stays not ready across stop and start until it loads`() {
        val tab = createTab("https://a.example", id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction(tab.id, true))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setContent(state, store, lifecycleOwner = lifecycleOwner)
        assertNull(state.contentReady.value)

        store.dispatch(EngineAction.LinkEngineSessionAction(tab.id, mock()))
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, true))
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        store.dispatch(ContentAction.UpdateLoadingStateAction(tab.id, false))
        composeRule.waitForIdle()
        val ready = state.contentReady.value
        assertNotNull(ready)
        assertEquals("a", ready!!.tabId)
        assertTrue(state.isCurrent(ready))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `an internal page drawn ready while CREATED is not ready until STARTED`() {
        val tab = createTab(ABOUT_HOME_URL, id = "a")
        val store = BrowserStore(BrowserState(tabs = listOf(tab), selectedTabId = tab.id))
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        setContent(state, store, mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }), lifecycleOwner)
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()

        val ready = state.contentReady.value
        assertNotNull(ready)
        assertEquals("a", ready!!.tabId)
        assertTrue(state.isCurrent(ready))
    }

    private fun redPageLambda(nonce: Int): InternalPage = { _ -> nonce.let { RedPage() } }

    private fun setContent(
        state: WebContentState,
        store: BrowserStore,
        internalPages: Map<String, InternalPage> = emptyMap(),
        lifecycleOwner: TestLifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED),
        extra: @Composable () -> Unit = {},
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                WebContent(state, store, Target.SelectedTab, internalPages = internalPages)
                extra()
            }
        }
        composeRule.waitForIdle()
    }

    @Composable
    private fun InternalPageScope.RedPage() {
        Box(Modifier.fillMaxSize().background(Color.Red))
        LaunchedEffect(Unit) { onContentReady() }
    }

    @Composable
    private fun TestPage() {
        Box(Modifier.fillMaxSize().testTag(PAGE_TAG))
    }
}

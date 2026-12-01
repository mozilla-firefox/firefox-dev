/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.browser.state.action.BrowserAction
import mozilla.components.browser.state.action.ContentAction
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.browser.thumbnails.facts.BrowserThumbnailsFacts
import mozilla.components.concept.engine.utils.ABOUT_HOME_URL
import mozilla.components.lib.state.Middleware
import mozilla.components.support.base.Component
import mozilla.components.support.base.facts.Action
import mozilla.components.support.base.facts.Fact
import mozilla.components.support.base.facts.processor.CollectionProcessor
import mozilla.components.support.test.mock
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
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
class WebContentThumbnailsTest {

    @get:Rule val composeRule = createComposeRule()

    private val actions = mutableListOf<BrowserAction>()
    private val recordingMiddleware: Middleware<BrowserState, BrowserAction> = { _, next, action ->
        actions.add(action)
        // The reducer requires ThumbnailsMiddleware to handle this action; the test only records it.
        if (action !is ContentAction.UpdateThumbnailAction) next(action)
    }
    private var thumbnails: WebContentThumbnails? = null
    private val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    @Test
    fun `ready web content is captured and dispatched`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store)

        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)

        assertEquals(listOf(thumbnailAction("a")), actions.filterIsInstance<ContentAction.UpdateThumbnailAction>())
    }

    @Test
    fun `no capture is started when the OS is low on memory`() {
        val store = storeWithTab(loaded = false)
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store)

        thumbnails!!.testLowMemory = true
        thumbnails!!.requestScreenshot(BrowserThumbnailsFacts.CaptureAttemptedTriggers.EXTERNAL_REQUEST)

        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    fun `a failed capture dispatches nothing`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store)

        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(null)

        assertTrue(actions.filterIsInstance<ContentAction.UpdateThumbnailAction>().isEmpty())
    }

    @Test
    fun `a loaded tab composed below STARTED is captured once the lifecycle starts`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        setContent(WebContentState(view), store, lifecycleOwner)
        assertTrue(view.captureRequests.isEmpty())

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)

        assertEquals(listOf(thumbnailAction("a")), actions.filterIsInstance<ContentAction.UpdateThumbnailAction>())
    }

    @Test
    fun `thumbnails composed after WebContent capture content that was ready before`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store, thumbnailsFirst = false)

        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)

        assertEquals(1, actions.filterIsInstance<ContentAction.UpdateThumbnailAction>().size)
    }

    @Test
    fun `thumbnails composed before WebContent capture ready content`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store, thumbnailsFirst = true)

        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)

        assertEquals(1, actions.filterIsInstance<ContentAction.UpdateThumbnailAction>().size)
    }

    @Test
    fun `requesting a screenshot captures without a readiness change`() {
        val store = storeWithTab(loaded = false)
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store)
        assertTrue(view.captureRequests.isEmpty())

        thumbnails!!.requestScreenshot(BrowserThumbnailsFacts.CaptureAttemptedTriggers.TAB_COUNTER_CLICK)
        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)

        assertEquals(listOf(thumbnailAction("a")), actions.filterIsInstance<ContentAction.UpdateThumbnailAction>())
    }

    @Test
    fun `requesting a screenshot of an internal page that is not ready does nothing`() {
        val store = BrowserStore(BrowserState(tabs = listOf(createTabOn(ABOUT_HOME_URL, "a")), selectedTabId = "a"))
        val view = RecordingEngineView(testContext)
        setContent(
            WebContentState(view),
            store,
            pages = mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> Box(Modifier.fillMaxSize()) }),
        )

        CollectionProcessor.withFactCollection { facts ->
            thumbnails!!.requestScreenshot(BrowserThumbnailsFacts.CaptureAttemptedTriggers.TAB_COUNTER_CLICK)

            assertTrue(facts.isEmpty())
        }
        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    fun `stale ready content is not captured`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        setContent(state, store)
        val ready = state.contentReady.value!!
        store.dispatch(ContentAction.UpdateLoadingStateAction("a", true))
        composeRule.waitForIdle()
        view.captureRequests.clear()

        thumbnails!!.onContentReady(ready)

        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    fun `a successful capture emits the attempted, duration and result facts`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        val trigger = BrowserThumbnailsFacts.CaptureAttemptedTriggers.EXTERNAL_REQUEST
        setContent(WebContentState(view), store)
        view.captureRequests.clear()

        CollectionProcessor.withFactCollection { facts ->
            thumbnails!!.requestScreenshot(trigger)
            assertEquals(1, view.captureRequests.size)
            view.captureRequests.single()(bitmap)

            assertSuccessfulCaptureFacts(facts, trigger)
        }
    }

    @Test
    fun `a capture without a bitmap emits the null bitmap fact`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store)
        view.captureRequests.clear()

        CollectionProcessor.withFactCollection { facts ->
            thumbnails!!.requestScreenshot(BrowserThumbnailsFacts.CaptureAttemptedTriggers.EXTERNAL_REQUEST)
            assertEquals(1, view.captureRequests.size)
            view.captureRequests.single()(null)

            val thumbnailFacts = facts.filter { it.component == Component.BROWSER_THUMBNAILS }
            assertEquals(3, thumbnailFacts.size)
            assertResult(BrowserThumbnailsFacts.CaptureResults.NULL_BITMAP, thumbnailFacts[2])
        }
    }

    @Test
    fun `a capture skipped for low memory emits the attempted and low memory facts`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        setContent(WebContentState(view), store)
        thumbnails!!.testLowMemory = true

        CollectionProcessor.withFactCollection { facts ->
            thumbnails!!.requestScreenshot(BrowserThumbnailsFacts.CaptureAttemptedTriggers.EXTERNAL_REQUEST)

            val thumbnailFacts = facts.filter { it.component == Component.BROWSER_THUMBNAILS }
            assertEquals(
                listOf(
                    BrowserThumbnailsFacts.Items.CAPTURE_ATTEMPTED,
                    BrowserThumbnailsFacts.Items.CAPTURE_RESULT,
                ),
                thumbnailFacts.map { it.item },
            )
            assertResult(BrowserThumbnailsFacts.CaptureResults.LOW_MEMORY, thumbnailFacts[1])
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `linking the engine session under a ready internal page does not capture it again`() {
        val tab = createTab(ABOUT_HOME_URL, id = "a")
        val store =
            BrowserStore(
                BrowserState(tabs = listOf(tab), selectedTabId = tab.id),
                middleware = listOf(recordingMiddleware),
            )
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        CollectionProcessor.withFactCollection { facts ->
            setContent(state, store, pages = mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }))
            composeRule.onRoot().captureToImage()
            composeRule.waitForIdle()

            assertSuccessfulCaptureFacts(facts, BrowserThumbnailsFacts.CaptureAttemptedTriggers.LOAD_COMPLETED)
        }
        val initialReady = state.contentReady.value
        assertNotNull(initialReady)
        val initialThumbnails = actions.filterIsInstance<ContentAction.UpdateThumbnailAction>()
        assertEquals(1, initialThumbnails.size)
        assertNotNull(initialThumbnails[0].thumbnail)
        actions.clear()

        CollectionProcessor.withFactCollection { facts ->
            store.dispatch(EngineAction.LinkEngineSessionAction(tab.id, mock()))
            composeRule.waitForIdle()
            composeRule.onRoot().captureToImage()
            composeRule.waitForIdle()

            assertSame(initialReady, state.contentReady.value)
            assertTrue(state.isCurrent(initialReady!!))
            assertTrue(actions.filterIsInstance<ContentAction.UpdateThumbnailAction>().isEmpty())
            assertTrue(facts.filter { it.component == Component.BROWSER_THUMBNAILS }.isEmpty())
        }
        assertTrue(view.captureRequests.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a ready internal page becomes ready and is captured again after stopping and starting`() {
        val tab = createTabOn(ABOUT_HOME_URL, id = "a")
        val store =
            BrowserStore(
                BrowserState(tabs = listOf(tab), selectedTabId = tab.id),
                middleware = listOf(recordingMiddleware),
            )
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setContent(
            state,
            store,
            lifecycleOwner = lifecycleOwner,
            pages = mapOf<String, InternalPage>(ABOUT_HOME_URL to { _ -> RedPage() }),
        )
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()
        val firstReady = state.contentReady.value!!
        assertEquals(1, actions.filterIsInstance<ContentAction.UpdateThumbnailAction>().size)

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
        composeRule.waitForIdle()
        composeRule.onRoot().captureToImage()
        composeRule.waitForIdle()

        val secondReady = state.contentReady.value
        assertNotNull(secondReady)
        assertNotSame(firstReady, secondReady)
        assertEquals(tab.id, secondReady!!.tabId)
        assertTrue(state.isCurrent(secondReady))
        val capturedThumbnails = actions.filterIsInstance<ContentAction.UpdateThumbnailAction>()
        assertEquals(2, capturedThumbnails.size)
        assertNotNull(capturedThumbnails[1].thumbnail)
    }

    @Test
    fun `a loaded tab starting a load while CREATED is not captured when STARTED`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        setContent(state, store, lifecycleOwner = lifecycleOwner, thumbnailsFirst = true)
        assertNull(state.contentReady.value)

        CollectionProcessor.withFactCollection { facts ->
            store.dispatch(ContentAction.UpdateLoadingStateAction("a", true))
            composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
            composeRule.waitForIdle()

            assertNull(state.contentReady.value)
            assertTrue(view.captureRequests.isEmpty())
            assertTrue(actions.filterIsInstance<ContentAction.UpdateThumbnailAction>().isEmpty())
            assertTrue(
                facts.none {
                    it.component == Component.BROWSER_THUMBNAILS &&
                        it.item == BrowserThumbnailsFacts.Items.CAPTURE_ATTEMPTED
                }
            )
        }
    }

    @Test
    fun `a loaded web tab is captured again after stopping and starting`() {
        val store = storeWithLoadedTab()
        val view = RecordingEngineView(testContext)
        val state = WebContentState(view)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setContent(state, store, lifecycleOwner = lifecycleOwner)
        assertEquals(1, view.captureRequests.size)
        view.captureRequests.single()(bitmap)
        assertEquals(1, actions.filterIsInstance<ContentAction.UpdateThumbnailAction>().size)
        view.captureRequests.clear()

        composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        assertNull(state.contentReady.value)
        assertTrue(view.captureRequests.isEmpty())

        CollectionProcessor.withFactCollection { facts ->
            composeRule.runOnUiThread { lifecycleOwner.currentState = Lifecycle.State.STARTED }
            composeRule.waitForIdle()
            assertEquals(1, view.captureRequests.size)
            view.captureRequests.single()(bitmap)

            assertSuccessfulCaptureFacts(facts, BrowserThumbnailsFacts.CaptureAttemptedTriggers.LOAD_COMPLETED)
        }
        assertEquals(
            listOf(thumbnailAction("a"), thumbnailAction("a")),
            actions.filterIsInstance<ContentAction.UpdateThumbnailAction>(),
        )
    }

    @Composable
    private fun InternalPageScope.RedPage() {
        Box(Modifier.fillMaxSize().background(Color.Red))
        LaunchedEffect(Unit) { onContentReady() }
    }

    private fun assertSuccessfulCaptureFacts(facts: List<Fact>, trigger: String) {
        val thumbnailFacts = facts.filter { it.component == Component.BROWSER_THUMBNAILS }
        assertEquals(
            listOf(
                BrowserThumbnailsFacts.Items.CAPTURE_ATTEMPTED,
                BrowserThumbnailsFacts.Items.CAPTURE_DURATION,
                BrowserThumbnailsFacts.Items.CAPTURE_RESULT,
            ),
            thumbnailFacts.map { it.item },
        )
        assertEquals(trigger, thumbnailFacts[0].value)
        assertTrue(thumbnailFacts[1].metadata!!.containsKey(BrowserThumbnailsFacts.MetadataKeys.DURATION_MS))
        assertResult(BrowserThumbnailsFacts.CaptureResults.SUCCEEDED, thumbnailFacts[2])
    }

    private fun assertResult(result: String, fact: Fact) {
        assertEquals(Action.IMPLEMENTATION_DETAIL, fact.action)
        assertEquals(BrowserThumbnailsFacts.Items.CAPTURE_RESULT, fact.item)
        assertEquals(result, fact.value)
    }

    private fun thumbnailAction(tabId: String) = ContentAction.UpdateThumbnailAction(tabId, bitmap)

    private fun storeWithLoadedTab() = storeWithTab(loaded = true)

    private fun storeWithTab(loaded: Boolean): BrowserStore {
        val store =
            BrowserStore(
                BrowserState(tabs = listOf(createTabOn("https://a.example", "a")), selectedTabId = "a"),
                middleware = listOf(recordingMiddleware),
            )
        if (loaded) store.dispatch(ContentAction.UpdateFirstContentfulPaintStateAction("a", true))
        return store
    }

    private fun setContent(
        state: WebContentState,
        store: BrowserStore,
        lifecycleOwner: TestLifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED),
        thumbnailsFirst: Boolean = false,
        pages: Map<String, InternalPage> = emptyMap(),
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                if (thumbnailsFirst) thumbnails = rememberWebContentThumbnails(state, store)
                WebContent(state, store, Target.SelectedTab, internalPages = pages)
                if (!thumbnailsFirst) thumbnails = rememberWebContentThumbnails(state, store)
            }
        }
        composeRule.waitForIdle()
    }
}

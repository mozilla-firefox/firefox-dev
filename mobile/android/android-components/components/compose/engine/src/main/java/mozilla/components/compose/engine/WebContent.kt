/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.action.LastAccessAction
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.state.SessionState
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView

/**
 * Composes an [EngineView] obtained from the given [Engine] and renders the web content of the [target] from the
 * [store] on it.
 *
 * @param engine The [Engine] used to create the [EngineView].
 * @param store The [BrowserStore] holding the tab state.
 * @param target The [Target] tab to render.
 * @param modifier [Modifier] applied to the layout holding the [EngineView] and any internal page.
 * @param internalPages Pages shown instead of the web content for specific URLs. See the other overload.
 */
@Composable
fun WebContent(
    engine: Engine,
    store: BrowserStore,
    target: Target,
    modifier: Modifier = Modifier,
    internalPages: Map<String, InternalPage> = emptyMap(),
) {
    WebContent(rememberWebContentState(engine), store, target, modifier, internalPages)
}

/**
 * Composes the [EngineView] of [engineState] and renders the web content of the [target] from the [store] on it.
 * Releases the [EngineView] when there is no tab, the tab has crashed, or the lifecycle is below
 * [Lifecycle.State.STARTED]. Updates the tab's last access time when rendering it and its last visible time when it
 * stops showing it.
 *
 * @param engineState The [WebContentState] of where and how the tab is rendered.
 * @param store The [BrowserStore] holding the tab state.
 * @param target The [Target] tab to render.
 * @param modifier [Modifier] applied to the layout holding the [EngineView] and any internal page.
 * @param internalPages Pages shown instead of the web content when the target tab's `content.url` equals a key exactly,
 *   for example `ABOUT_HOME_URL`. The [EngineView] stays composed and keeps rendering the tab underneath, so session
 *   history, back/forward and restore keep working through the engine. The page gets the target tab and an
 *   [InternalPageScope]. It is recomposed with a new tab only when the tab's id, url, private flag or crashed state
 *   changes; read the store for anything else. Nothing is shown for a crashed tab. While a page is shown, touches do
 *   not reach the [EngineView], and it is hidden from accessibility and keyboard focus. Because the web content then
 *   gets no input, parents following its scrolling (for example browser chrome hosts) should stop following scrolling
 *   and disable pull to refresh while an internal page is shown. [WebContentState.captureThumbnail] captures the page
 *   while the lifecycle is at least [Lifecycle.State.STARTED] and once it reported its content ready, whether or not
 *   the engine session exists yet; pages should draw an opaque background.
 */
@Composable
fun WebContent(
    engineState: WebContentState,
    store: BrowserStore,
    target: Target,
    modifier: Modifier = Modifier,
    internalPages: Map<String, InternalPage> = emptyMap(),
) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val isStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    SideEffect { engineState.isStarted = isStarted }
    // Stopping drops captures in flight and makes what is shown report ready again once started.
    DisposableEffect(engineState, isStarted) {
        if (isStarted) engineState.internalPage?.rearm()
        onDispose { if (isStarted) engineState.invalidateShownContent() }
    }

    DisposableEffect(engineState) {
        onDispose {
            stampLastVisibleAt(store, engineState)
            engineState.internalPage = null
            engineState.invalidateShownContent()
        }
    }

    val (selectedTab, pageTab, loadTab) = rememberObservedTabs(store, target)
    val pageTabValue = pageTab.value
    val internalPage = pageTabValue?.takeUnless { it.engineState.crashed }?.let { internalPages[it.content.url] }

    // What is shown changes with the tab, its internal page (or its url), or its engine session while web content is
    // shown: captures started before are dropped and the content is not ready until the page or the web content reports
    // it again.
    DisposableEffect(
        engineState,
        pageTabValue?.id,
        pageTabValue?.content?.url.takeIf { internalPage != null },
        selectedTab.value?.engineState?.engineSession.takeIf { internalPage == null },
        internalPage,
    ) {
        engineState.invalidateShownContent()
        onDispose {}
    }
    WebReadinessEffect(engineState, loadTab.value, hasInternalPage = internalPage != null, isStarted = isStarted)

    Box(modifier.fillMaxSize()) {
        EngineViewContent(engineState, store, selectedTab, isStarted)

        if (pageTabValue != null && internalPage != null) {
            key(pageTabValue.id) { InternalPageOverlay(engineState, pageTabValue, internalPage, isStarted) }
        }
    }

    if (pageTabValue != null && internalPage != null) {
        CoverEngineViewEffect(engineState)
    }
}

/** Observes the [target] tab fields needed to render, show internal pages, and track load readiness. */
@Composable
private fun rememberObservedTabs(store: BrowserStore, target: Target): ObservedTabs {
    val targetKey =
        when (target) {
            is Target.Tab -> target::class to target.tabId
            is Target.CustomTab -> target::class to target.customTabId
            Target.SelectedTab -> Target.SelectedTab
        }
    return key(targetKey) {
        val selectedTab =
            target.observeAsComposableStateFrom(
                store = store,
                observe = { tab ->
                    // Render if the tab itself changed or when the state of the linked engine session changes
                    listOf(
                        tab?.id,
                        tab?.engineState?.engineSession,
                        tab?.engineState?.crashed,
                        tab?.content?.firstContentfulPaint,
                    )
                },
            )
        val pageTab =
            target.observeAsComposableStateFrom(
                store = store,
                observe = { tab ->
                    // Show or update an internal page if the tab, its url, mode or crashed state changed
                    listOf(tab?.id, tab?.content?.url, tab?.content?.private, tab?.engineState?.crashed)
                },
            )
        val loadTab =
            target.observeAsComposableStateFrom(
                store = store,
                observe = { tab ->
                    listOf(
                        tab?.id,
                        tab?.engineState?.engineSession,
                        tab?.content?.loading,
                        tab?.content?.firstContentfulPaint,
                        tab?.engineState?.crashed,
                    )
                },
            )
        ObservedTabs(selectedTab, pageTab, loadTab)
    }
}

/** Hosts the [EngineView] of [engineState] and renders the tab of [selectedTab] on it. */
@Composable
private fun EngineViewContent(
    engineState: WebContentState,
    store: BrowserStore,
    selectedTab: State<SessionState?>,
    isStarted: Boolean,
) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { engineState.engineView.asView() },
        update = { view ->
            val engineView = view as EngineView
            val tab = selectedTab.value
            val session = tab?.engineState?.engineSession
            when {
                tab == null || tab.engineState.crashed || !isStarted -> {
                    stampLastVisibleAt(store, engineState)
                    engineView.release()
                }
                session == null -> {
                    stampLastVisibleAt(store, engineState)
                    // This tab does not have an EngineSession that we can render yet. Let's dispatch an
                    // action to request creating one. Once one was created and linked to this session, this
                    // method will get invoked again.
                    store.dispatch(EngineAction.CreateEngineSessionAction(tab.id))
                }
                else -> {
                    if (tab.id != engineState.shown.tabId) {
                        stampLastVisibleAt(store, engineState)
                    }
                    store.dispatch(LastAccessAction.UpdateLastAccessAction(tab.id, System.currentTimeMillis()))
                    engineState.shown.tabId = tab.id
                    engineView.render(session)
                }
            }
        },
    )
}

/** Hides the [EngineView] of [engineState] from accessibility and keyboard focus while this is composed. */
@Composable
private fun CoverEngineViewEffect(engineState: WebContentState) {
    DisposableEffect(engineState) {
        val view = engineState.engineView.asView()
        val importantForAccessibility = view.importantForAccessibility
        val viewGroup = view as? ViewGroup
        val descendantFocusability = viewGroup?.descendantFocusability

        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        viewGroup?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        view.findFocus()?.clearFocus()

        onDispose {
            view.importantForAccessibility = importantForAccessibility
            if (viewGroup != null && descendantFocusability != null) {
                viewGroup.descendantFocusability = descendantFocusability
            }
        }
    }
}

private data class ObservedTabs(
    val selected: State<SessionState?>,
    val page: State<SessionState?>,
    val load: State<SessionState?>,
)

private class RenderedWebContent {
    var hasRendered = false // a tab was seen since this effect started for its WebContentState
    var tabId: String? = null
    var session: EngineSession? = null
    var hadFirstContentfulPaint = false
    var wasStarted = false

    fun isSameTab(tab: SessionState?): Boolean = tab != null && tabId == tab.id

    fun canMarkReady(tab: SessionState, isStarted: Boolean): Boolean =
        !hasRendered || tabId == tab.id || (isStarted && !wasStarted)

    fun record(tab: SessionState?, session: EngineSession?, isStarted: Boolean, keepSession: Boolean) {
        hasRendered = hasRendered || tab != null
        tabId = tab?.id
        if (!keepSession) {
            this.session = session
        }
        hadFirstContentfulPaint = tab?.content?.firstContentfulPaint == true
        wasStarted = isStarted
    }
}

/**
 * Marks the web content shown as ready once its tab has an engine session, loaded and painted, and again each time the
 * lifecycle starts; marks it not ready when it loads again, its paint is reset, it crashes, or it gets a new engine
 * session.
 */
@Composable
private fun WebReadinessEffect(
    engineState: WebContentState,
    tab: SessionState?,
    hasInternalPage: Boolean,
    isStarted: Boolean,
) {
    val previous = remember(engineState) { RenderedWebContent() }
    val content = tab?.content
    val session = tab?.engineState?.engineSession
    val crashed = tab?.engineState?.crashed == true
    DisposableEffect(
        engineState,
        tab?.id,
        session,
        content?.loading,
        content?.firstContentfulPaint,
        crashed,
        hasInternalPage,
        isStarted,
    ) {
        val waitForSessionLoad = updateWebReadiness(engineState, previous, tab, hasInternalPage, isStarted)
        previous.record(tab, session, isStarted, keepSession = waitForSessionLoad)
        onDispose {}
    }
}

private fun updateWebReadiness(
    engineState: WebContentState,
    previous: RenderedWebContent,
    tab: SessionState?,
    hasInternalPage: Boolean,
    isStarted: Boolean,
): Boolean {
    val session = tab?.engineState?.engineSession
    val isSameTab = previous.isSameTab(tab)
    val isNewSession = isSameTab && previous.session !== session
    return when {
        tab == null -> false
        hasInternalPage -> false // internal pages report their own readiness
        tab.engineState.crashed -> {
            if (isSameTab) engineState.invalidateShownContent()
            false
        }
        session == null -> false // nothing rendered yet; linking invalidates
        tab.content.loading || !tab.content.firstContentfulPaint -> {
            if (isSameTab) engineState.invalidateShownContent() // a new load, reload, or paint reset
            false
        }
        isNewSession && previous.hadFirstContentfulPaint ->
            true // a restored session with the paint of the old one: wait for its load
        !isStarted -> false // ready only while started; starting runs this effect again
        previous.canMarkReady(tab, isStarted) -> {
            engineState.markContentReady(tab.id)
            false
        }
        else -> false
    }
}

/** Shows the internal [page] of [tab] over the web content, and keeps it drawn into a layer so it can be captured. */
@Composable
private fun InternalPageOverlay(
    engineState: WebContentState,
    tab: SessionState,
    page: InternalPage,
    isStarted: Boolean,
) {
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val capture =
        remember(engineState, layer, scope, tab.content.url, page) { InternalPageCapture(tab.id, layer, scope) }
    DisposableEffect(engineState, capture) {
        engineState.internalPage = capture
        onDispose {
            if (engineState.internalPage === capture) {
                engineState.internalPage = null
            }
        }
    }
    Box(
        Modifier.fillMaxSize()
            // A pointer input node makes hit-testing stop at this overlay, so the AndroidView sibling gets no
            // touches. It does not consume them, so the page's own gestures and ancestors that observe touches still
            // see them.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .drawWithContent {
                val readyRequests = capture.readyRequests // read: a ready request makes the page draw again
                capture.redrawRequests // read: an invalidation makes a ready page draw and re-mark ready
                if (size.width < 1f || size.height < 1f) {
                    drawContent()
                    return@drawWithContent
                }
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
                recordInternalPageDraw(engineState, capture, readyRequests, isStarted)
            }
    ) {
        key(capture) { with(capture) { page(tab) } }
    }
}

private fun recordInternalPageDraw(
    engineState: WebContentState,
    capture: InternalPageCapture,
    readyRequests: Int,
    isStarted: Boolean,
) {
    if (readyRequests != capture.drawnReadyRequests) {
        capture.drawnReadyRequests = readyRequests
        capture.isReady = true
        capture.pendingReady = true
    }
    if (capture.pendingReady && isStarted) {
        capture.pendingReady = false
        engineState.markContentReady(capture.tabId)
    }
}

private fun stampLastVisibleAt(store: BrowserStore, engineState: WebContentState) {
    engineState.shown.tabId?.let { id ->
        store.dispatch(LastAccessAction.UpdateLastVisibleAtAction(id, System.currentTimeMillis()))
        engineState.shown.tabId = null
        engineState.invalidateShownContent()
    }
}

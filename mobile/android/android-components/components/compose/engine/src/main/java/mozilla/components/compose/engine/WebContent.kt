/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.action.LastAccessAction
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.state.SessionState
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineView

/**
 * Composes an [EngineView] obtained from the given [Engine] and renders the web content of the [target] from the
 * [store] on it.
 *
 * @param engine The [Engine] used to create the [EngineView].
 * @param store The [BrowserStore] holding the tab state.
 * @param target The [Target] tab to render.
 * @param modifier [Modifier] applied to the underlying [AndroidView].
 */
@Composable
fun WebContent(
    engine: Engine,
    store: BrowserStore,
    target: Target,
    modifier: Modifier = Modifier,
) {
    WebContent(rememberWebContentState(engine), store, target, modifier)
}

/**
 * Composes the [EngineView] of [state] and renders the web content of the [target] from the [store] on it.
 * Releases the [EngineView] when there is no tab, the tab has crashed, or the lifecycle is below
 * [Lifecycle.State.STARTED], and renders the tab again when the lifecycle starts. Updates the tab's last access time
 * when rendering it and its last visible time when it stops showing it.
 *
 * @param state The [WebContentState] of where and how the tab is rendered.
 * @param store The [BrowserStore] holding the tab state.
 * @param target The [Target] tab to render.
 * @param modifier [Modifier] applied to the underlying [AndroidView].
 */
@Composable
fun WebContent(
    state: WebContentState,
    store: BrowserStore,
    target: Target,
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    // Not keyed on the state: when the state changes, the view of the previous one must release the tab before the
    // view of the new one renders it.
    val shownView = remember { ShownView() }
    val currentStore by rememberUpdatedState(store)
    val currentTarget by rememberUpdatedState(target)

    val targetKey =
        when (target) {
            is Target.Tab -> target::class to target.tabId
            is Target.CustomTab -> target::class to target.customTabId
            Target.SelectedTab -> Target.SelectedTab
        }
    val selectedTab =
        key(targetKey) {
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
        }

    // Composition is paused while the window is stopped, so lifecycle changes are handled from their events: a stop
    // and the following start would otherwise never recompose. The tab is read from the store, whose observation in
    // composition resumes only after this start.
    LifecycleStartEffect(state, lifecycleOwner = lifecycleOwner) {
        if (shownView.released) {
            renderTab(state.engineView, currentStore, currentTarget.lookupIn(currentStore), isStarted = true, shownView)
        }
        onStopOrDispose {
            // After a change of state, the view of the new state already took over.
            if (shownView.view == null || shownView.view === state.engineView) {
                stampLastVisibleAt(currentStore, shownView)
                shownView.released = true
                state.engineView.release()
            }
        }
    }

    // A new state composes its own view.
    key(state) {
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { state.engineView.asView() },
            update = { view ->
                val isStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                renderTab(view as EngineView, store, selectedTab.value, isStarted, shownView)
            },
        )
    }
}

/** What a [WebContent] shows. */
private class ShownView {
    /** The [EngineView] the tab was last rendered on or released from. */
    var view: EngineView? = null

    /** The id of the tab rendered on [view], or `null` when none is. */
    var tabId: String? = null

    /**
     * Whether [view] was released and must render the tab again when the lifecycle starts. Not set before the first
     * `update` of the [AndroidView], which renders the tab: it can run after the lifecycle effect.
     */
    var released = false
}

private fun renderTab(
    engineView: EngineView,
    store: BrowserStore,
    tab: SessionState?,
    isStarted: Boolean,
    shownView: ShownView,
) {
    val previousView = shownView.view
    if (previousView != null && previousView !== engineView) {
        // The state changed: the session can only be shown by one view at a time. The tab stays visible if the new
        // view renders it too, so its last visible time is only updated when another tab is rendered.
        previousView.release()
    }
    shownView.view = engineView
    if (tab == null || tab.engineState.crashed || !isStarted) {
        stampLastVisibleAt(store, shownView)
        shownView.released = true
        engineView.release()
    } else {
        shownView.released = false
        val session = tab.engineState.engineSession
        if (session == null) {
            // This tab does not have an EngineSession that we can render yet. Let's dispatch an
            // action to request creating one. Once one was created and linked to this session, this
            // method will get invoked again.
            store.dispatch(EngineAction.CreateEngineSessionAction(tab.id))
        } else {
            if (tab.id != shownView.tabId) {
                stampLastVisibleAt(store, shownView)
            }
            store.dispatch(LastAccessAction.UpdateLastAccessAction(tab.id, System.currentTimeMillis()))
            shownView.tabId = tab.id
            engineView.render(session)
        }
    }
}

private fun stampLastVisibleAt(store: BrowserStore, shownView: ShownView) {
    shownView.tabId?.let { id ->
        store.dispatch(LastAccessAction.UpdateLastVisibleAtAction(id, System.currentTimeMillis()))
        shownView.tabId = null
    }
}

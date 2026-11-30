/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.action.LastAccessAction
import mozilla.components.browser.state.helper.Target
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
 * Composes the [EngineView] of [engineState] and renders the web content of the [target] from the [store] on it.
 * Releases the [EngineView] when there is no tab, the tab has crashed, or the lifecycle is below
 * [Lifecycle.State.STARTED]. Updates the tab's last access time when rendering it and its last visible time when it
 * stops showing it.
 *
 * @param engineState The [WebContentState] of where and how the tab is rendered.
 * @param store The [BrowserStore] holding the tab state.
 * @param target The [Target] tab to render.
 * @param modifier [Modifier] applied to the underlying [AndroidView].
 */
@Composable
fun WebContent(
    engineState: WebContentState,
    store: BrowserStore,
    target: Target,
    modifier: Modifier = Modifier,
) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val isStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val renderedTabId = remember { RenderedTab() }

    DisposableEffect(engineState) { onDispose { stampLastVisibleAt(store, renderedTabId) } }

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

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { engineState.engineView.asView() },
        update = { view ->
            val engineView = view as EngineView

            val tab = selectedTab.value
            if (tab == null || tab.engineState.crashed || !isStarted) {
                stampLastVisibleAt(store, renderedTabId)
                engineView.release()
            } else {
                val session = tab.engineState.engineSession
                if (session == null) {
                    // This tab does not have an EngineSession that we can render yet. Let's dispatch an
                    // action to request creating one. Once one was created and linked to this session, this
                    // method will get invoked again.
                    store.dispatch(EngineAction.CreateEngineSessionAction(tab.id))
                } else {
                    if (tab.id != renderedTabId.id) {
                        stampLastVisibleAt(store, renderedTabId)
                    }
                    store.dispatch(LastAccessAction.UpdateLastAccessAction(tab.id, System.currentTimeMillis()))
                    renderedTabId.id = tab.id
                    engineView.render(session)
                }
            }
        },
    )
}

private class RenderedTab(var id: String? = null)

private fun stampLastVisibleAt(store: BrowserStore, holder: RenderedTab) {
    holder.id?.let { id ->
        store.dispatch(LastAccessAction.UpdateLastVisibleAtAction(id, System.currentTimeMillis()))
        holder.id = null
    }
}

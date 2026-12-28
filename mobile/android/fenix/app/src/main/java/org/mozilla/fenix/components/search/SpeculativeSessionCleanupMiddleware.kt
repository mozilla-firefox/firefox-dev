/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.components.search

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import mozilla.components.browser.state.selector.selectedTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import mozilla.components.lib.state.Middleware
import mozilla.components.lib.state.Store
import org.mozilla.fenix.components.appstate.AppAction
import org.mozilla.fenix.components.appstate.AppAction.SearchAction.SearchEnded
import org.mozilla.fenix.components.appstate.AppState

/**
 * [Middleware] that closes the engine session prepared when a search started if the search ends without using it.
 *
 * @param engine [Engine] holding the prepared session.
 * @param browserStore [BrowserStore] used to check if the selected tab still needs the prepared session.
 * @param scope [CoroutineScope] for closing the prepared session, which is only allowed on the main thread.
 */
class SpeculativeSessionCleanupMiddleware(
    private val engine: Engine,
    private val browserStore: BrowserStore,
    private val scope: CoroutineScope = MainScope(),
) : Middleware<AppState, AppAction> {
    override fun invoke(
        store: Store<AppState, AppAction>,
        next: (AppAction) -> Unit,
        action: AppAction,
    ) {
        if (action is SearchEnded && store.state.searchState.isSearchActive) {
            // A tab opened by the search only takes the prepared session after the search ended.
            val selectedTab = browserStore.state.selectedTab
            if (selectedTab == null || selectedTab.engineState.engineSession != null) {
                scope.launch { engine.clearSpeculativeSession() }
            }
        }

        next(action)
    }
}

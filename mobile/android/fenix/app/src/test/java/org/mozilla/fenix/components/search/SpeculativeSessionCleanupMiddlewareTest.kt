/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.components.search

import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.browser.state.state.TabSessionState
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import org.junit.Test
import org.mozilla.fenix.components.AppStore
import org.mozilla.fenix.components.appstate.AppAction.SearchAction.SearchEnded
import org.mozilla.fenix.components.appstate.AppAction.SearchAction.SearchStarted

class SpeculativeSessionCleanupMiddlewareTest {
    private val engine: Engine = mockk(relaxed = true)

    @Test
    fun `GIVEN the selected tab already has an engine session WHEN search ends THEN close the prepared session`() {
        val appStore = buildAppStore(createTab("https://mozilla.org", engineSession = mockk()))
        appStore.dispatch(SearchStarted())

        appStore.dispatch(SearchEnded)

        verify(exactly = 1) { engine.clearSpeculativeSession() }
    }

    @Test
    fun `GIVEN there is no selected tab WHEN search ends THEN close the prepared session`() {
        val appStore = buildAppStore(selectedTab = null)
        appStore.dispatch(SearchStarted())

        appStore.dispatch(SearchEnded)

        verify(exactly = 1) { engine.clearSpeculativeSession() }
    }

    @Test
    fun `GIVEN the selected tab still waits for its engine session WHEN search ends THEN keep the prepared session`() {
        val appStore = buildAppStore(createTab("https://mozilla.org"))
        appStore.dispatch(SearchStarted())

        appStore.dispatch(SearchEnded)

        verify(exactly = 0) { engine.clearSpeculativeSession() }
    }

    @Test
    fun `GIVEN no search is in progress WHEN search is reported as ended THEN keep the prepared session`() {
        val appStore = buildAppStore(selectedTab = null)

        appStore.dispatch(SearchEnded)

        verify(exactly = 0) { engine.clearSpeculativeSession() }
    }

    @OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher
    private fun buildAppStore(selectedTab: TabSessionState?): AppStore {
        val browserStore =
            BrowserStore(BrowserState(tabs = listOfNotNull(selectedTab), selectedTabId = selectedTab?.id))

        return AppStore(
            middlewares =
                listOf(SpeculativeSessionCleanupMiddleware(engine, browserStore, TestScope(UnconfinedTestDispatcher())))
        )
    }
}

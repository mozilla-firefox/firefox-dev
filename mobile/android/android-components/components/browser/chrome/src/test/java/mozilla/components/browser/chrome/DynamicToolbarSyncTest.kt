/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.browser.chrome.FakeEngineView.SyncCall
import mozilla.components.browser.chrome.utils.ChromeLayoutState
import mozilla.components.browser.chrome.utils.ChromeMode
import mozilla.components.browser.chrome.utils.syncDynamicToolbar
import mozilla.components.compose.engine.WebContentState
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DynamicToolbarSyncTest {
    private lateinit var engineView: FakeEngineView
    private lateinit var webContentState: WebContentState
    private val layoutState =
        ChromeLayoutState().apply {
            topBarsHeightPx = 100
            bottomBarsHeightPx = 150
        }

    @Before
    fun setup() {
        engineView = FakeEngineView(testContext)
        webContentState = WebContentState(engineView)
    }

    @Test
    fun `GIVEN top and bottom dynamic bars WHEN synced THEN the engine view is configured with both bars height`() {
        webContentState.syncDynamicToolbar(mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(listOf(SyncCall.MaxHeight(250)), engineView.syncCalls)
    }

    @Test
    fun `GIVEN partly hidden bars WHEN synced THEN the engine view is told how much of the page the bars cover`() {
        layoutState.hiddenFraction = 0.2f

        webContentState.syncDynamicToolbar(mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(
            listOf(SyncCall.MaxHeight(250), SyncCall.Clipping(-50)),
            engineView.syncCalls,
        )
    }

    @Test
    fun `GIVEN nearly hidden bars WHEN synced THEN the engine view treats them as fully hidden`() {
        layoutState.hiddenFraction = 0.995f

        webContentState.syncDynamicToolbar(mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(listOf(-250), engineView.verticalClippingCalls)
    }

    @Test
    fun `GIVEN hidden or fixed chrome WHEN synced THEN max height is zero and clipping is not re-sent`() {
        layoutState.hiddenFraction = 0.2f
        webContentState.syncDynamicToolbar(mode = ChromeMode.Dynamic, layoutState = layoutState)

        webContentState.syncDynamicToolbar(mode = ChromeMode.Hidden, layoutState = layoutState)
        webContentState.syncDynamicToolbar(mode = ChromeMode.Fixed, layoutState = layoutState)

        assertEquals(
            listOf(
                SyncCall.MaxHeight(250),
                SyncCall.Clipping(-50),
                SyncCall.MaxHeight(0),
            ),
            engineView.syncCalls,
        )
    }
}

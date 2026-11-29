/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.browser.chrome.FakeEngineView.SyncCall
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EngineViewSyncTest {
    private lateinit var engineView: FakeEngineView
    private lateinit var engineSync: EngineViewSync
    private val layoutState =
        ChromeLayoutState().apply {
            topBarsHeightPx = 100
            bottomBarsHeightPx = 150
        }

    @Before
    fun setup() {
        engineView = FakeEngineView(testContext)
        engineSync = EngineViewSync()
    }

    @Test
    fun `GIVEN top and bottom dynamic bars WHEN synced THEN the engine view is configured with both bars height`() {
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(listOf(SyncCall.MaxHeight(250)), engineView.syncCalls)
    }

    @Test
    fun `GIVEN partly hidden bars WHEN synced THEN the engine view is told how much of the page the bars cover`() {
        layoutState.hiddenFraction = 0.2f

        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(
            listOf(SyncCall.MaxHeight(250), SyncCall.Clipping(-50)),
            engineView.syncCalls,
        )
    }

    @Test
    fun `GIVEN nearly hidden bars WHEN synced THEN the engine view treats them as fully hidden`() {
        layoutState.hiddenFraction = 0.995f

        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(listOf(-250), engineView.verticalClippingCalls)
    }

    @Test
    fun `GIVEN the bars did not change WHEN synced again THEN the engine view is not told again`() {
        layoutState.hiddenFraction = 0.2f
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(listOf(250), engineView.maxHeightCalls)
        assertEquals(listOf(-50), engineView.verticalClippingCalls)
    }

    @Test
    fun `GIVEN the same clipping WHEN the bars change height THEN the clipping is sent again after the new max height`() {
        layoutState.hiddenFraction = 0.2f
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        layoutState.topBarsHeightPx = 200
        layoutState.bottomBarsHeightPx = 300
        layoutState.hiddenFraction = 0.1f
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(
            listOf(
                SyncCall.MaxHeight(250),
                SyncCall.Clipping(-50),
                SyncCall.MaxHeight(500),
                SyncCall.Clipping(-50),
            ),
            engineView.syncCalls,
        )
    }

    @Test
    fun `GIVEN hidden or fixed chrome WHEN synced THEN max height is zero and clipping is not re-sent`() {
        layoutState.hiddenFraction = 0.2f
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        engineSync.sync(engineView = engineView, mode = ChromeMode.Hidden, layoutState = layoutState)
        engineSync.sync(engineView = engineView, mode = ChromeMode.Fixed, layoutState = layoutState)

        assertEquals(
            listOf(
                SyncCall.MaxHeight(250),
                SyncCall.Clipping(-50),
                SyncCall.MaxHeight(0),
            ),
            engineView.syncCalls,
        )
    }

    @Test
    fun `GIVEN null engineView WHEN synced THEN nothing happens`() {
        engineSync.sync(engineView = null, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertTrue(engineView.syncCalls.isEmpty())
    }

    @Test
    fun `GIVEN a new engineView WHEN synced THEN max height and clipping are re-applied`() {
        layoutState.hiddenFraction = 0.2f
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        val secondView = FakeEngineView(testContext)
        engineSync.sync(engineView = secondView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(
            listOf(SyncCall.MaxHeight(250), SyncCall.Clipping(-50)),
            secondView.syncCalls,
        )
    }

    @Test
    fun `GIVEN engineView goes A to null to A WHEN synced THEN values are re-applied`() {
        layoutState.hiddenFraction = 0.2f
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)
        engineSync.sync(engineView = null, mode = ChromeMode.Dynamic, layoutState = layoutState)
        engineSync.sync(engineView = engineView, mode = ChromeMode.Dynamic, layoutState = layoutState)

        assertEquals(
            listOf(
                SyncCall.MaxHeight(250),
                SyncCall.Clipping(-50),
                SyncCall.MaxHeight(250),
                SyncCall.Clipping(-50),
            ),
            engineView.syncCalls,
        )
    }
}

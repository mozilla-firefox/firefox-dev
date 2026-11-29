/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import mozilla.components.browser.chrome.utils.ChromeLayoutState
import org.junit.Assert.assertEquals
import org.junit.Test

class ChromeLayoutStateTest {
    private val layoutState = ChromeLayoutState()

    @Test
    fun `GIVEN bars of different heights WHEN partly hidden THEN each bar moves by the same fraction of its own height`() {
        layoutState.topBarsHeightPx = 100
        layoutState.bottomBarsHeightPx = 50

        layoutState.hiddenFraction = 0.5f

        assertEquals(-50, layoutState.topBarsOffsetPx)
        assertEquals(25, layoutState.bottomBarsOffsetPx)
    }

    @Test
    fun `GIVEN top bars WHEN they are partly hidden THEN the engine view stays right below their visible part`() {
        layoutState.topBarsHeightPx = 100

        layoutState.hiddenFraction = 0.3f

        assertEquals(70, layoutState.engineViewTranslationY)
    }

    @Test
    fun `GIVEN no top bars WHEN the bars are partly hidden THEN the engine view is not moved`() {
        layoutState.bottomBarsHeightPx = 100

        layoutState.hiddenFraction = 0.3f

        assertEquals(0, layoutState.engineViewTranslationY)
    }

    @Test
    fun `GIVEN top bars WHEN scrolling THEN the top bars follow the scrolled distance`() {
        layoutState.topBarsHeightPx = 100
        layoutState.bottomBarsHeightPx = 200

        layoutState.scrollBy(30f)

        assertEquals(0.3f, layoutState.hiddenFraction, 0.0001f)
        assertEquals(-30, layoutState.topBarsOffsetPx)
        assertEquals(60, layoutState.bottomBarsOffsetPx)
    }

    @Test
    fun `GIVEN only bottom bars WHEN scrolling THEN the bottom bars follow the scrolled distance`() {
        layoutState.bottomBarsHeightPx = 200

        layoutState.scrollBy(50f)

        assertEquals(0.25f, layoutState.hiddenFraction, 0.0001f)
        assertEquals(50, layoutState.bottomBarsOffsetPx)
    }

    @Test
    fun `GIVEN top bars covering only the status bar area WHEN scrolling THEN the bottom bars follow the scrolled distance`() {
        layoutState.topBarsHeightPx = 24
        layoutState.topSystemBarHeightPx = 24
        layoutState.bottomBarsHeightPx = 200

        layoutState.scrollBy(50f)

        assertEquals(0.25f, layoutState.hiddenFraction, 0.0001f)
        assertEquals(50, layoutState.bottomBarsOffsetPx)
    }

    @Test
    fun `GIVEN top bars covering the status bar area and more WHEN scrolling THEN the top bars follow the scrolled distance`() {
        layoutState.topBarsHeightPx = 124
        layoutState.topSystemBarHeightPx = 24
        layoutState.bottomBarsHeightPx = 200

        layoutState.scrollBy(31f)

        assertEquals(0.25f, layoutState.hiddenFraction, 0.0001f)
        assertEquals(-31, layoutState.topBarsOffsetPx)
    }

    @Test
    fun `WHEN scrolling past either end THEN the bars stop fully hidden or fully shown`() {
        layoutState.topBarsHeightPx = 100

        layoutState.scrollBy(500f)
        assertEquals(1f, layoutState.hiddenFraction, 0f)

        layoutState.scrollBy(-500f)
        assertEquals(0f, layoutState.hiddenFraction, 0f)
    }

    @Test
    fun `GIVEN no measured bars WHEN scrolling THEN nothing moves`() {
        layoutState.scrollBy(50f)

        assertEquals(0f, layoutState.hiddenFraction, 0f)
    }
}

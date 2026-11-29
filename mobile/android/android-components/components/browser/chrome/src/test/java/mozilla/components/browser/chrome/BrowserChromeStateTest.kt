/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import mozilla.components.browser.chrome.BrowserChromeState.ScrollLock.ActiveAccessibilityServices
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserChromeStateTest {
    @Test
    fun `contentOverlapsBottomBars reflects whether bottom bars draw over content in each mode`() {
        val state = BrowserChromeState()

        // Dynamic
        assertTrue(state.contentOverlapsBottomBars)

        // DynamicShowing
        state.disableScrolling()
        assertTrue(state.contentOverlapsBottomBars)
        state.enableScrolling()

        // Fixed
        state.scrollLocks.add(ActiveAccessibilityServices)
        assertFalse(state.contentOverlapsBottomBars)
        state.scrollLocks.remove(ActiveAccessibilityServices)

        // Hidden
        state.isVisible = false
        assertFalse(state.contentOverlapsBottomBars)
    }
}

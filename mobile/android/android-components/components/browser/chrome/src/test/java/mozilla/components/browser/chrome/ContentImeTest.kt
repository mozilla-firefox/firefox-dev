/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import mozilla.components.browser.chrome.utils.ContentIme
import mozilla.components.browser.chrome.utils.updateSettledIme
import org.junit.Assert.assertEquals
import org.junit.Test

class ContentImeTest {
    @Test
    fun `updateSettledIme keeps keyboard removed height at 0 when keyboard reopens mid-hide until settled`() {
        val holder = ContentIme()

        assertEquals(800, updateSettledIme(currentIme = 800, targetIme = 800, imeHolder = holder))
        assertEquals(0, updateSettledIme(currentIme = 400, targetIme = 0, imeHolder = holder))
        assertEquals(0, updateSettledIme(currentIme = 400, targetIme = 800, imeHolder = holder))
        assertEquals(800, updateSettledIme(currentIme = 800, targetIme = 800, imeHolder = holder))
    }
}

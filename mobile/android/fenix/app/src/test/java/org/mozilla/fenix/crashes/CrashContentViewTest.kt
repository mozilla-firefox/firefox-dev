/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.crashes

import android.view.View.GONE
import android.view.View.VISIBLE
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CrashContentViewTest {

    @Test
    fun `WHEN show is called THEN remember the controller, bind the checkbox state and display the View`() {
        val view = CrashContentView(testContext)
        val controller = createController(isCheckboxVisible = true, isCheckboxInitiallyChecked = true)

        view.show(controller)

        assertTrue(view.controller === controller)
        assertTrue(view.showSendReportCheckbox)
        assertTrue(view.sendReportChecked)
        assertEquals(VISIBLE, view.visibility)
    }

    @Test
    fun `WHEN hide is called THEN remove the View from layout`() {
        val view = CrashContentView(testContext)
        view.show(createController())

        view.hide()

        assertEquals(GONE, view.visibility)
    }

    @Test
    fun `GIVEN Auto Setting WHEN show is called again THEN the checkbox is re-checked`() {
        val view = CrashContentView(testContext)
        val controller = createController(isCheckboxVisible = true, isCheckboxInitiallyChecked = true)

        view.show(controller)
        view.sendReportChecked = false
        view.show(controller)

        assertTrue(view.sendReportChecked)
    }

    @Test
    fun `GIVEN Never Setting WHEN show is called THEN the checkbox is hidden`() {
        val view = CrashContentView(testContext)

        view.show(createController(isCheckboxVisible = false, isCheckboxInitiallyChecked = false))

        assertFalse(view.showSendReportCheckbox)
    }

    @Test
    fun `GIVEN the checkbox is checked WHEN restore is clicked THEN close and restore the tab while sending the report`() {
        val view = CrashContentView(testContext)
        val controller = createController(isCheckboxVisible = true, isCheckboxInitiallyChecked = true)
        view.show(controller)

        view.onRestoreClick()

        verify { controller.handleCloseAndRestore(true) }
    }

    @Test
    fun `GIVEN the checkbox is unchecked WHEN close is clicked THEN close the tab without sending the report`() {
        val view = CrashContentView(testContext)
        val controller = createController(isCheckboxVisible = true, isCheckboxInitiallyChecked = true)
        view.show(controller)
        view.sendReportChecked = false

        view.onCloseClick()

        verify { controller.handleCloseAndRemove(false) }
    }

    private fun createController(isCheckboxVisible: Boolean = true, isCheckboxInitiallyChecked: Boolean = true) =
        mockk<CrashReporterController>(relaxed = true) {
            every { isCrashReportCheckboxVisible() } returns isCheckboxVisible
            every { isCrashReportCheckboxInitiallyChecked() } returns isCheckboxInitiallyChecked
        }
}

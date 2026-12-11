/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.crashes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.compose.base.theme.Theme
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.fenix.R
import org.mozilla.fenix.theme.FirefoxTheme

@RunWith(AndroidJUnit4::class)
class TabCrashedScreenTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun `WHEN the screen is shown THEN display the crash title, checkbox and buttons`() {
        setContent(showSendReportCheckbox = true)

        composeTestRule
            .onNodeWithText(testContext.getString(R.string.tab_crash_title_2, testContext.getString(R.string.app_name)))
            .assertExists()
        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.IMAGE).assertExists()
        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.SEND_REPORT_CHECKBOX).assertIsOn()
        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.RESTORE_BUTTON).assertExists()
        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.CLOSE_BUTTON).assertExists()
    }

    @Test
    fun `GIVEN the checkbox is hidden WHEN the screen is shown THEN do not display the checkbox`() {
        setContent(showSendReportCheckbox = false)

        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.SEND_REPORT_CHECKBOX).assertDoesNotExist()
    }

    @Test
    fun `WHEN the checkbox is clicked THEN it is toggled`() {
        setContent(showSendReportCheckbox = true)

        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.SEND_REPORT_CHECKBOX).performClick().assertIsOff()
        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.SEND_REPORT_CHECKBOX).performClick().assertIsOn()
    }

    @Test
    fun `WHEN the buttons are clicked THEN invoke the matching callbacks`() {
        val clicks = mutableListOf<String>()
        setContent(
            showSendReportCheckbox = true,
            onRestoreClick = { clicks.add("restore") },
            onCloseClick = { clicks.add("close") },
        )

        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.RESTORE_BUTTON).performClick()
        composeTestRule.onNodeWithTag(TabCrashedScreenTestTags.CLOSE_BUTTON).performClick()

        assertEquals(listOf("restore", "close"), clicks)
    }

    private fun setContent(
        showSendReportCheckbox: Boolean,
        onRestoreClick: () -> Unit = {},
        onCloseClick: () -> Unit = {},
    ) {
        composeTestRule.setContent {
            var checked by remember { mutableStateOf(true) }

            FirefoxTheme(theme = Theme.Light) {
                TabCrashedScreen(
                    showSendReportCheckbox = showSendReportCheckbox,
                    sendReportChecked = checked,
                    onSendReportCheckedChange = { checked = it },
                    onRestoreClick = onRestoreClick,
                    onCloseClick = onCloseClick,
                )
            }
        }
    }
}

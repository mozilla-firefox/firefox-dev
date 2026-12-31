/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.base.list

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyNotDefined
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.compose.base.theme.AcornTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListItemTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun `GIVEN no long click handler WHEN a clickable list item is shown THEN it has no long click action`() {
        composeTestRule.setContent {
            AcornTheme {
                TextListItem(label = LABEL, onClick = {})
            }
        }

        composeTestRule.onNodeWithText(LABEL).assertHasClickAction().assert(keyNotDefined(SemanticsActions.OnLongClick))
    }

    @Test
    fun `GIVEN a long click handler WHEN the list item is long clicked THEN only the long click handler is invoked`() {
        var clicks = 0
        var longClicks = 0
        composeTestRule.setContent {
            AcornTheme {
                TextListItem(label = LABEL, onClick = { clicks++ }, onLongClick = { longClicks++ })
            }
        }

        composeTestRule.onNodeWithText(LABEL).assert(keyIsDefined(SemanticsActions.OnLongClick)).performTouchInput {
            longClick()
        }

        composeTestRule.runOnIdle {
            assertEquals(0, clicks)
            assertEquals(1, longClicks)
        }
    }

    private companion object {
        const val LABEL = "Label"
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.base.button

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.compose.base.R
import mozilla.components.support.test.robolectric.testContext
import mozilla.components.ui.icons.R as iconsR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IconButtonTest {
    @get:Rule val composeTestRule = createComposeRule()

    private fun setContent(enabled: Boolean = true, onClickLabel: String? = null, onClick: () -> Unit = {}) {
        composeTestRule.setContent {
            IconButton(
                onClick = onClick,
                contentDescription = "Bookmark",
                modifier = Modifier.testTag(TEST_TAG),
                onClickLabel = onClickLabel,
                enabled = enabled,
            ) {
                Icon(painter = painterResource(iconsR.drawable.mozac_ic_bookmark_24), contentDescription = null)
            }
        }
    }

    @Test
    fun `WHEN the button is clicked THEN onClick is invoked`() {
        var clicks = 0
        setContent { clicks++ }

        composeTestRule.onNodeWithTag(TEST_TAG).assertIsEnabled().performClick()

        assertEquals(1, clicks)
    }

    @Test
    fun `WHEN the button is disabled THEN it is not enabled for semantics and clicks are ignored`() {
        var clicks = 0
        setContent(enabled = false) { clicks++ }

        composeTestRule.onNodeWithTag(TEST_TAG).assertIsNotEnabled().performClick()

        assertEquals(0, clicks)
    }

    @Test
    fun `WHEN the button is displayed THEN its content description is exposed with the button role`() {
        setContent()

        val node = composeTestRule.onNodeWithTag(TEST_TAG).assertContentDescriptionEquals("Bookmark")

        assertEquals(Role.Button, node.fetchSemanticsNode().config[SemanticsProperties.Role])
    }

    @Test
    fun `GIVEN an onClickLabel WHEN the button is displayed THEN it labels the click action which still invokes onClick`() {
        var clicks = 0
        val onClickLabel = testContext.getString(R.string.mozac_compose_base_a11y_action_label_expand)
        setContent(onClickLabel = onClickLabel) { clicks++ }

        val node = composeTestRule.onNodeWithTag(TEST_TAG)
        assertEquals(onClickLabel, node.fetchSemanticsNode().config[SemanticsActions.OnClick].label)

        node.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, clicks)
    }

    @Test
    fun `GIVEN no onClickLabel WHEN the button is displayed THEN the click action has no label`() {
        setContent()

        assertNull(composeTestRule.onNodeWithTag(TEST_TAG).fetchSemanticsNode().config[SemanticsActions.OnClick].label)
    }

    @Test
    fun `WHEN the button is displayed THEN it keeps a 48dp minimum touch target`() {
        setContent()

        composeTestRule.onNodeWithTag(TEST_TAG).assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
    }

    @Test
    fun `WHEN the button is displayed THEN it occupies 48dp in its parent layout`() {
        composeTestRule.setContent {
            Box(modifier = Modifier.testTag(CONTAINER_TAG)) {
                IconButton(onClick = {}, contentDescription = "Bookmark") {
                    Icon(painter = painterResource(iconsR.drawable.mozac_ic_bookmark_24), contentDescription = null)
                }
            }
        }

        composeTestRule.onNodeWithTag(CONTAINER_TAG).assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
    }

    private companion object {
        const val CONTAINER_TAG = "container"
        const val TEST_TAG = "iconButton"
    }
}

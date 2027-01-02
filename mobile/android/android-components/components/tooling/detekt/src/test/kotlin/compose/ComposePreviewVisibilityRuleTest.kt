/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.tooling.detekt.compose

import io.gitlab.arturbosch.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class ComposePreviewVisibilityRuleTest {
    @Test
    fun `GIVEN a public preview WHEN linting THEN it is flagged`() {
        assertEquals(
            listOf("Make the preview `TitlePreview` private."),
            lint("@Preview @Composable fun TitlePreview() {}"),
        )
    }

    @Test
    fun `GIVEN an internal preview WHEN linting THEN it is flagged`() {
        assertEquals(
            listOf("Make the preview `TitlePreview` private."),
            lint("@Preview @Composable internal fun TitlePreview() {}"),
        )
    }

    @Test
    fun `GIVEN a private preview WHEN linting THEN it is not flagged`() {
        assertEquals(emptyList<String>(), lint("@Preview @Composable private fun TitlePreview() {}"))
    }

    @Test
    fun `GIVEN a preview annotation with arguments WHEN linting a public preview THEN it is flagged`() {
        assertEquals(
            listOf("Make the preview `TitlePreview` private."),
            lint("@Composable @Preview(name = \"Title\", widthDp = 320) fun TitlePreview() {}"),
        )
    }

    @Test
    fun `GIVEN several preview annotations WHEN linting a public preview THEN it is flagged once`() {
        assertEquals(
            listOf("Make the preview `TitlePreview` private."),
            lint("@Preview(name = \"Small\") @Preview(name = \"Large\") @Composable fun TitlePreview() {}"),
        )
    }

    @Test
    fun `GIVEN a multipreview annotation WHEN linting a public preview THEN it is flagged`() {
        listOf(
                "PreviewDynamicColors",
                "PreviewFontScale",
                "PreviewLightDark",
                "PreviewScreenSizes",
                "FlexibleWindowLightDarkPreview",
                "FlexibleWindowPreview",
                "PreviewNumericSystems",
            )
            .forEach { annotation ->
                assertEquals(
                    annotation,
                    listOf("Make the preview `Title` private."),
                    lint("@$annotation @Composable fun Title() {}"),
                )
            }
    }

    @Test
    fun `GIVEN a public preview in a class WHEN linting THEN it is flagged`() {
        assertEquals(
            listOf("Make the preview `TitlePreview` private."),
            lint("class TitleFragment { @Preview @Composable fun TitlePreview() {} }"),
        )
    }

    @Test
    fun `GIVEN a public composable named like a preview without a preview annotation WHEN linting THEN it is not flagged`() {
        assertEquals(emptyList<String>(), lint("@Composable fun TitlePreview() {}"))
    }

    @Test
    fun `GIVEN a public composable with a preview parameter WHEN linting THEN it is not flagged`() {
        assertEquals(
            emptyList<String>(),
            lint("@Composable fun Title(@PreviewParameter(ThemeProvider::class) theme: Theme) {}"),
        )
    }

    private fun lint(code: String) = ComposePreviewVisibilityRule().lint(code).map { it.message }
}

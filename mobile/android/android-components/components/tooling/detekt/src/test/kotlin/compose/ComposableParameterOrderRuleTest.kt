/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.tooling.detekt.compose

import io.gitlab.arturbosch.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class ComposableParameterOrderRuleTest {
    @Test
    fun `GIVEN a required parameter after an optional one WHEN linting a composable THEN it is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, text: String) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf("Reorder the parameters of `Title`: move the optional `modifier` after the required parameters."),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN several optional parameters before required ones WHEN linting a composable THEN each misplaced optional parameter is named`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(text: String, modifier: Modifier = Modifier, color: Color, size: Int = 1, onClick: () -> Unit, style: Style) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf(
                "Reorder the parameters of `Title`: move the optional `modifier`, `size` after the required parameters."
            ),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN a required lambda in the middle WHEN linting a composable THEN it is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, onClick: () -> Unit, enabled: Boolean = true) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf("Reorder the parameters of `Title`: move the optional `modifier` after the required parameters."),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN a required parameter and a trailing lambda after an optional one WHEN linting a composable THEN it is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, text: String, content: @Composable () -> Unit) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf("Reorder the parameters of `Title`: move the optional `modifier` after the required parameters."),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN the required parameters come first WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(text: String, modifier: Modifier = Modifier, enabled: Boolean = true) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN only required parameters WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(text: String, onClick: () -> Unit) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN a required composable lambda comes last WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, content: @Composable () -> Unit) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN a required nullable composable lambda comes last WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, action: (@Composable () -> Unit)?) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN a function that is not a composable WHEN linting THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    fun title(enabled: Boolean = true, text: String) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN an optional parameter before the modifier WHEN linting a composable THEN the modifier is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(text: String, enabled: Boolean = true, modifier: Modifier = Modifier) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf("Reorder the parameters of `Title`: make `modifier` the first optional parameter."),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN the modifier and a required parameter are both misplaced WHEN linting a composable THEN one finding names both fixes`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(enabled: Boolean = true, modifier: Modifier = Modifier, text: String) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf(
                "Reorder the parameters of `Title`: move the optional `enabled`, `modifier` after the required parameters and make `modifier` the first optional parameter."
            ),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN an optional lambda before the modifier WHEN linting a composable THEN the modifier is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(content: @Composable () -> Unit = {}, modifier: Modifier = Modifier) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf("Reorder the parameters of `Title`: make `modifier` the first optional parameter."),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN a second modifier parameter after other optional ones WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, enabled: Boolean = true, textModifier: Modifier = Modifier) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN a required modifier among the required parameters WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(text: String, modifier: Modifier, enabled: Boolean = true) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN a required callback comes last WHEN linting a composable THEN it is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, onClick: () -> Unit) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf("Reorder the parameters of `Title`: move the optional `modifier` after the required parameters."),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN a required callback that takes a composable lambda comes last WHEN linting a composable THEN it is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, decorate: (@Composable () -> Unit) -> Unit) {}
                    """
                        .trimIndent()
                )

        assertEquals(
            listOf("Reorder the parameters of `Title`: move the optional `modifier` after the required parameters."),
            findings.map { it.message },
        )
    }

    @Test
    fun `GIVEN an optional callback comes last WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, onClick: () -> Unit = {}) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }

    @Test
    fun `GIVEN a required composable lambda with a receiver comes last WHEN linting a composable THEN nothing is flagged`() {
        val findings =
            ComposableParameterOrderRule()
                .lint(
                    """
                    @Composable fun Title(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {}
                    """
                        .trimIndent()
                )

        assertEquals(emptyList<String>(), findings.map { it.message })
    }
}

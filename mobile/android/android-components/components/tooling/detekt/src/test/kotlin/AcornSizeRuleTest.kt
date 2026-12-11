/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.tooling.detekt

import io.gitlab.arturbosch.detekt.test.lint
import mozilla.components.tooling.detekt.acorn.AcornSizeRule
import org.junit.Assert.assertEquals
import org.junit.Test

class AcornSizeRuleTest {

    @Test
    fun `WHEN a size modifier uses a raw Dp value THEN usage is flagged`() {
        val icon = "Icon(painter = icon, modifier = Modifier.size(24.dp))"
        val code = fileContent(icon)

        val findings = AcornSizeRule().lint(code)

        assertEquals(1, findings.size)
        assertEquals(
            "Hardcoded size '24.dp' detected",
            findings.first().message,
        )
    }

    @Test
    fun `WHEN height and width modifiers use raw Dp values in a modifier chain THEN each usage is flagged`() {
        val box = "Box(modifier = Modifier.fillMaxWidth().height(48.dp).width(64.dp))"
        val code = fileContent(box)

        val findings = AcornSizeRule().lint(code)

        assertEquals(2, findings.size)
        assertEquals(
            "Hardcoded size '48.dp' detected",
            findings.first().message,
        )
        assertEquals(
            "Hardcoded size '64.dp' detected",
            findings[1].message,
        )
    }

    @Test
    fun `WHEN a size mixes raw and allowed Dp values THEN only the raw value is flagged`() {
        val box = "Box(Modifier.size(width = 55.dp, height = 0.dp))"
        val code = fileContent(box)

        val findings = AcornSizeRule().lint(code)

        assertEquals(1, findings.size)
        assertEquals(
            "Hardcoded size '55.dp' detected",
            findings.first().message,
        )
    }

    @Test
    fun `WHEN required size modifiers use raw Dp values THEN each usage is flagged`() {
        val box = "Box(Modifier.requiredHeight(4.dp).requiredWidth(8.dp).requiredSize(12.dp))"
        val code = fileContent(box)

        val findings = AcornSizeRule().lint(code)

        assertEquals(3, findings.size)
        assertEquals(
            "Hardcoded size '4.dp' detected",
            findings.first().message,
        )
        assertEquals(
            "Hardcoded size '8.dp' detected",
            findings[1].message,
        )
        assertEquals(
            "Hardcoded size '12.dp' detected",
            findings[2].message,
        )
    }

    @Test
    fun `WHEN size range modifiers use raw Dp values THEN each usage is flagged`() {
        val box = "Box(Modifier.heightIn(min = 56.dp).widthIn(max = 400.dp).sizeIn(minWidth = 48.dp))"
        val code = fileContent(box)

        val findings = AcornSizeRule().lint(code)

        assertEquals(3, findings.size)
        assertEquals(
            "Hardcoded size '56.dp' detected",
            findings.first().message,
        )
        assertEquals(
            "Hardcoded size '400.dp' detected",
            findings[1].message,
        )
        assertEquals(
            "Hardcoded size '48.dp' detected",
            findings[2].message,
        )
    }

    @Test
    fun `WHEN defaultMinSize uses raw Dp values THEN each usage is flagged`() {
        val box = "Box(Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 56.dp))"
        val code = fileContent(box)

        val findings = AcornSizeRule().lint(code)

        assertEquals(2, findings.size)
        assertEquals(
            "Hardcoded size '40.dp' detected",
            findings.first().message,
        )
        assertEquals(
            "Hardcoded size '56.dp' detected",
            findings[1].message,
        )
    }

    @Test
    fun `WHEN a size modifier uses Acorn size tokens THEN code is not flagged`() {
        val icon = "Icon(painter = icon, modifier = Modifier.size(FirefoxTheme.layout.size.static300))"
        val code = fileContent(icon)

        val findings = AcornSizeRule().lint(code)

        assertEquals(0, findings.size)
    }

    @Test
    fun `WHEN a size modifier uses an allowed Dp value THEN code is not flagged`() {
        val divider = "Box(Modifier.fillMaxWidth().height(1.dp))"
        val code = fileContent(divider)

        val findings = AcornSizeRule().lint(code)

        assertEquals(0, findings.size)
    }

    @Test
    fun `WHEN a Spacer is sized with a raw Dp value THEN code is not flagged`() {
        val spacer = "Spacer(Modifier.height(16.dp))"
        val code = fileContent(spacer)

        val findings = AcornSizeRule().lint(code)

        assertEquals(0, findings.size)
    }

    @Test
    fun `WHEN a Spacer uses defaultMinSize with a raw Dp value THEN code is not flagged`() {
        val spacer = "Spacer(Modifier.defaultMinSize(minHeight = 16.dp))"
        val code = fileContent(spacer)

        val findings = AcornSizeRule().lint(code)

        assertEquals(0, findings.size)
    }

    @Test
    fun `WHEN a Spacer is in the content lambda of a sized composable THEN only the composable is flagged`() {
        val box = "Box(Modifier.size(48.dp)) { Spacer(Modifier.width(4.dp)) }"
        val code = fileContent(box)

        val findings = AcornSizeRule().lint(code)

        assertEquals(1, findings.size)
        assertEquals(
            "Hardcoded size '48.dp' detected",
            findings.first().message,
        )
    }

    @Test
    fun `WHEN padding uses a raw Dp value THEN code is not flagged`() {
        val box = "Box(Modifier.padding(16.dp))"
        val code = fileContent(box)

        val findings = AcornSizeRule().lint(code)

        assertEquals(0, findings.size)
    }

    @Test
    fun `WHEN a size modifier uses a spacing token THEN usage is flagged`() {
        val code = fileContent("Icon(painter = icon, modifier = Modifier.size(AcornTheme.layout.space.static300))")

        val findings = AcornSizeRule().lint(code)

        assertEquals(1, findings.size)
        assertEquals(
            "Spacing token 'AcornTheme.layout.space.static300' used for size",
            findings.first().message,
        )
    }

    @Test
    fun `WHEN a size modifier uses a spacing token in arithmetic THEN code is not flagged`() {
        val code = fileContent("Box(Modifier.size(iconSize + (FirefoxTheme.layout.space.static100 * 2)))")

        val findings = AcornSizeRule().lint(code)

        assertEquals(0, findings.size)
    }

    @Test
    fun `WHEN a Spacer uses a spacing token THEN code is not flagged`() {
        val code = fileContent("Spacer(Modifier.height(FirefoxTheme.layout.space.static200))")

        val findings = AcornSizeRule().lint(code)

        assertEquals(0, findings.size)
    }
}

private fun fileContent(injectedComposableString: String) =
    """
    |package my.package
    |
    |/** My awesome class */
    |class ComposableClass () {
    |    @Composable
    |    fun FooScreen () {
    |       Column(
    |            modifier = modifier
    |                .wrapContentSize())
    |                {
    |                   $injectedComposableString
    |               }
    |      }
    |}
"""
        .trimMargin()

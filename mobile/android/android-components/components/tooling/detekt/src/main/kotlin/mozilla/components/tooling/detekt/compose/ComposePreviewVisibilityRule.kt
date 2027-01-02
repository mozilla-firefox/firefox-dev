/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.tooling.detekt.compose

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.isPrivate

/**
 * Checks that Compose previews are private.
 *
 * A preview is a function with one of the [PREVIEW_ANNOTATIONS]. Add new multipreview annotations to this list.
 */
class ComposePreviewVisibilityRule(config: Config = Config.empty) : Rule(config) {

    override val issue =
        Issue(
            id = "ComposePreviewVisibility",
            severity = Severity.Style,
            description = "Compose previews should be private.",
            debt = Debt.FIVE_MINS,
        )

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)

        if (function.isPrivate() || function.annotationEntries.none { it.isPreview() }) return

        report(
            CodeSmell(
                issue = issue,
                entity = Entity.atName(function),
                message = "Make the preview `${function.name}` private.",
            )
        )
    }

    private fun KtAnnotationEntry.isPreview() = shortName?.asString() in PREVIEW_ANNOTATIONS

    private companion object {
        val PREVIEW_ANNOTATIONS =
            setOf(
                "Preview",
                "PreviewDynamicColors",
                "PreviewFontScale",
                "PreviewLightDark",
                "PreviewScreenSizes",
                "FlexibleWindowLightDarkPreview",
                "FlexibleWindowPreview",
                "PreviewNumericSystems",
            )
    }
}

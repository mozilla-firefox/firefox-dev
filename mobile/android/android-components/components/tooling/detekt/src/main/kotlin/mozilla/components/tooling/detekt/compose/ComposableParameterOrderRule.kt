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
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtParameter

/**
 * Flags composables whose parameters are not declared in the order of the Compose API guidelines:
 * 1. Required parameters.
 * 2. An optional `modifier`.
 * 3. Other optional parameters.
 * 4. A trailing `@Composable` lambda, required or optional.
 *
 * See
 * https://android.googlesource.com/platform/frameworks/support/+/androidx-main/compose/docs/compose-component-api-guidelines.md#parameters-order
 */
class ComposableParameterOrderRule(config: Config = Config.empty) : Rule(config) {

    override val issue =
        Issue(
            id = "ComposableParameterOrder",
            severity = Severity.Style,
            description =
                "Composable parameters should be declared in this order: required parameters, `modifier`, other " +
                    "optional parameters, trailing `@Composable` lambda.",
            debt = Debt.FIVE_MINS,
        )

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)

        if (!function.isComposable()) return

        val parameters = function.valueParameters
        val orderedParameters = if (parameters.lastOrNull().isComposableLambda()) parameters.dropLast(1) else parameters
        val lastRequiredParameterIndex = orderedParameters.indexOfLast { !it.hasDefaultValue() }
        val misplacedOptionalParameters =
            orderedParameters.take(lastRequiredParameterIndex + 1).filter { it.hasDefaultValue() }
        val isModifierMisplaced = orderedParameters.filter { it.hasDefaultValue() }.indexOfFirst { it.isModifier() } > 0
        if (misplacedOptionalParameters.isEmpty() && !isModifierMisplaced) return

        val fixes =
            listOfNotNull(
                misplacedOptionalParameters
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(prefix = "move the optional ", postfix = " after the required parameters") {
                        "`${it.name}`"
                    },
                "make `modifier` the first optional parameter".takeIf { isModifierMisplaced },
            )

        report(
            CodeSmell(
                issue = issue,
                // Baseline entries match on text. Composables in the same file often share the text of a parameter,
                // such as `modifier: Modifier = Modifier`, so report the function instead.
                entity = Entity.atName(function),
                message = "Reorder the parameters of `${function.name}`: ${fixes.joinToString(" and ")}.",
            )
        )
    }

    private fun KtNamedFunction.isComposable() = annotationEntries.any { it.isComposable() }

    private fun KtAnnotationEntry.isComposable() = shortName?.asString() == "Composable"

    private fun KtParameter.isModifier() = name == "modifier"

    private fun KtParameter?.isComposableLambda(): Boolean {
        val typeReference = this?.typeReference ?: return false
        val nullableType = typeReference.typeElement as? KtNullableType
        val type = nullableType?.innerType ?: typeReference.typeElement
        val annotations = typeReference.annotationEntries + nullableType?.annotationEntries.orEmpty()
        return type is KtFunctionType && annotations.any { it.isComposable() }
    }
}

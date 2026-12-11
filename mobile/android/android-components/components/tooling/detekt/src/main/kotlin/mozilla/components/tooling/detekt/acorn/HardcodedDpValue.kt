/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.tooling.detekt.acorn

import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType

private val namedParameterRegex = "^[a-zA-Z0-9]+ =".toRegex()
private val dpRegex = ".[d,D]p$".toRegex()

/** Dp values that are allowed to be hardcoded instead of using an Acorn spacing token. */
internal val defaultAllowedDpValues = listOf("0", "0f", "1", "1f", "2", "2f")

/** Size modifiers that take Dp values, such as `height(16.dp)` or `sizeIn(minWidth = 48.dp)`. */
internal val sizeModifiers =
    setOf(
        "height",
        "width",
        "size",
        "heightIn",
        "widthIn",
        "sizeIn",
        "requiredHeight",
        "requiredWidth",
        "requiredSize",
        "requiredHeightIn",
        "requiredWidthIn",
        "requiredSizeIn",
        "defaultMinSize",
    )

/**
 * Returns true if this is a size modifier call whose nearest enclosing call is a Spacer, such as `height(16.dp)` in
 * `Spacer(Modifier.height(16.dp))`.
 */
internal fun KtCallExpression.isSpacerSizeModifier(): Boolean {
    return calleeExpression?.text in sizeModifiers &&
        getParentOfType<KtCallExpression>(true)?.calleeExpression?.text == "Spacer"
}

/**
 * An Acorn layout token family, read through `layout.space` or `layout.size`.
 *
 * @property label The family name used in findings.
 */
internal enum class AcornTokenFamily(val label: String) {
    SPACE("Spacing"),
    SIZE("Size"),
}

private val layoutTokenRegex = "^[\\w.]*\\blayout\\.(space|size)\\.[\\w.]+$".toRegex()

/**
 * Returns the family of the Acorn layout token passed as this argument, such as [AcornTokenFamily.SIZE] for
 * `AcornTheme.layout.size.static300`, or null if the argument isn't a bare token (e.g. it is used in arithmetic).
 */
internal fun KtValueArgument.acornTokenFamily(): AcornTokenFamily? {
    val expression = getArgumentExpression()?.text ?: return null
    return when (layoutTokenRegex.find(expression)?.groupValues?.get(1)) {
        "space" -> AcornTokenFamily.SPACE
        "size" -> AcornTokenFamily.SIZE
        else -> null
    }
}

/**
 * Returns the hardcoded Dp value of this argument without its unit, such as `16` for `16.dp`, or null if the argument
 * isn't a Dp value.
 */
internal fun KtValueArgument.hardcodedDpValue(): String? {
    if (!text.contains(".Dp", ignoreCase = true)) return null
    return text.replaceFirst(namedParameterRegex, "").replaceFirst(dpRegex, "").trim()
}

/**
 * Returns the finding message if this argument is a hardcoded Dp value that isn't allowed, or a bare token of
 * [wrongFamily], or null otherwise.
 *
 * @param usage What the value is used for in the message, such as "padding".
 * @param allowedValues Dp values that may be hardcoded.
 * @param wrongFamily The token family that must not be used for this [usage].
 */
internal fun KtValueArgument.layoutValueViolation(
    usage: String,
    allowedValues: List<String>,
    wrongFamily: AcornTokenFamily,
): String? {
    val value = hardcodedDpValue()
    return when {
        value != null -> "Hardcoded $usage '$value.dp' detected".takeIf { value !in allowedValues }
        acornTokenFamily() == wrongFamily ->
            "${wrongFamily.label} token '${getArgumentExpression()?.text}' used for $usage"
        else -> null
    }
}

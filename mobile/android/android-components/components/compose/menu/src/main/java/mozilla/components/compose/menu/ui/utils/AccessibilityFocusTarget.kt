/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.menu.ui.utils

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.getAllSemanticsNodes

/** Marks the node that [moveAccessibilityFocusToTarget] gives the accessibility focus to. */
internal val AccessibilityFocusTarget = SemanticsPropertyKey<Unit>("AccessibilityFocusTarget")

/** Marks this node as the one that [moveAccessibilityFocusToTarget] gives the accessibility focus to. */
internal fun SemanticsPropertyReceiver.accessibilityFocusTarget() {
    this[AccessibilityFocusTarget] = Unit
}

/**
 * Gives the accessibility focus to the first node marked with [accessibilityFocusTarget] (Compose has no API for this).
 *
 * Returns false without doing anything when no node is marked or the marked node is not visible to the user yet,
 * otherwise whether the focus was moved.
 */
internal fun View.moveAccessibilityFocusToTarget(): Boolean {
    val id =
        (this as? RootForTest)
            ?.semanticsOwner
            ?.getAllSemanticsNodes(mergingEnabled = true)
            ?.firstOrNull { AccessibilityFocusTarget in it.config }
            ?.id ?: return false
    val provider = accessibilityNodeProvider ?: return false
    if (provider.createAccessibilityNodeInfo(id)?.isVisibleToUser != true) return false
    return provider.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
}

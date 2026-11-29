/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import android.view.View
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat.Type.statusBars
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Hides the system bars while the bars of [layoutState], which also cover the system bars areas, are fully scrolled off
 * screen and shows them again as soon as the bars start being revealed or when leaving the composition.
 *
 * The navigation bar is hidden only when shown at the bottom of the screen, otherwise hiding it would just leave an
 * empty area on the side of the screen.
 *
 * The system bars are not changed in [ChromeMode.Hidden], which other features like fullscreen support may configure.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SystemBarsAutoHide(
    layoutState: ChromeLayoutState,
    mode: () -> ChromeMode,
    insetsController: (Window, View) -> WindowInsetsControllerCompat = WindowCompat::getInsetsController,
) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val currentMode by rememberUpdatedState(mode)
    val isNavigationBarAtBottom = WindowInsets.navigationBarsIgnoringVisibility.getBottom(LocalDensity.current) > 0
    val systemBarsTypes = if (isNavigationBarAtBottom) systemBars() else statusBars()

    LaunchedEffect(window, view, systemBarsTypes, layoutState) {
        val controller = insetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        var areHidden = false

        try {
            snapshotFlow {
                when (val resolvedMode = currentMode()) {
                    ChromeMode.Hidden -> null
                    else -> resolvedMode.isDynamic && layoutState.hiddenFraction >= 1f
                }
            }
                .distinctUntilChanged()
                .collect { shouldHide ->
                    when {
                        shouldHide == true -> controller.hide(systemBarsTypes)
                        shouldHide == false && areHidden -> controller.show(systemBarsTypes)
                    }
                    areHidden = shouldHide == true
                }
        } finally {
            if (areHidden) controller.show(systemBarsTypes)
        }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type.navigationBars
import androidx.core.view.WindowInsetsCompat.Type.statusBars
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.browser.chrome.utils.ChromeLayoutState
import mozilla.components.browser.chrome.utils.ChromeMode
import mozilla.components.browser.chrome.utils.SystemBarsAutoHide
import mozilla.components.support.test.mock
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

@RunWith(AndroidJUnit4::class)
class SystemBarsAutoHideTest {
    @get:Rule val composeRule = createComposeRule()

    private var layoutState by mutableStateOf(ChromeLayoutState())
    private var mode by mutableStateOf(ChromeMode.Dynamic)
    private var isShown by mutableStateOf(true)
    private lateinit var insetsController: WindowInsetsControllerCompat
    private lateinit var composeView: View

    @Before
    fun setup() {
        insetsController = mock()

        composeRule.setContent {
            composeView = LocalView.current
            if (isShown) {
                SystemBarsAutoHide(
                    layoutState = layoutState,
                    mode = { mode },
                    insetsController = { _, _ -> insetsController },
                )
            }
        }
        composeRule.runOnIdle { dispatchNavigationBarInsets(Insets.of(0, 0, NAVIGATION_BAR_INSET, 0)) }
    }

    @Test
    fun `GIVEN the bars are shown THEN the system bars are not changed`() {
        composeRule.waitForIdle()

        verify(insetsController, never()).hide(anyInt())
        verify(insetsController, never()).show(anyInt())
    }

    @Test
    fun `GIVEN the bars are partly hidden THEN the system bars are not changed`() {
        composeRule.runOnIdle { layoutState.hiddenFraction = 0.99f }
        composeRule.waitForIdle()

        verify(insetsController, never()).hide(anyInt())
    }

    @Test
    fun `WHEN the bars are fully scrolled off screen THEN hide the status bar until swiping from the screen edge`() {
        composeRule.runOnIdle { layoutState.hiddenFraction = 1f }
        composeRule.waitForIdle()

        verify(insetsController).systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        verify(insetsController).hide(statusBars())
    }

    @Test
    fun `GIVEN the navigation bar is at the bottom WHEN the bars are fully scrolled off screen THEN hide all system bars`() {
        composeRule.runOnIdle { dispatchNavigationBarInsets(Insets.of(0, 0, 0, NAVIGATION_BAR_INSET)) }

        composeRule.runOnIdle { layoutState.hiddenFraction = 1f }
        composeRule.waitForIdle()

        verify(insetsController).hide(systemBars())
    }

    @Test
    fun `GIVEN hidden system bars WHEN the bars start being revealed THEN show the system bars`() {
        composeRule.runOnIdle { layoutState.hiddenFraction = 1f }

        composeRule.runOnIdle { layoutState.hiddenFraction = 0.99f }
        composeRule.waitForIdle()

        verify(insetsController).show(statusBars())
    }

    @Test
    fun `GIVEN fixed bars WHEN the bars are fully hidden THEN the system bars are not hidden`() {
        composeRule.runOnIdle {
            mode = ChromeMode.Fixed
            layoutState.hiddenFraction = 1f
        }
        composeRule.waitForIdle()

        verify(insetsController, never()).hide(anyInt())
    }

    @Test
    fun `GIVEN hidden chrome WHEN the bars are fully hidden THEN the system bars are not changed`() {
        composeRule.runOnIdle {
            mode = ChromeMode.Hidden
            layoutState.hiddenFraction = 1f
        }
        composeRule.waitForIdle()

        verify(insetsController, never()).hide(anyInt())
        verify(insetsController, never()).show(anyInt())
    }

    @Test
    fun `GIVEN hidden system bars WHEN the chrome is removed THEN show the system bars`() {
        composeRule.runOnIdle { layoutState.hiddenFraction = 1f }

        composeRule.runOnIdle { isShown = false }
        composeRule.waitForIdle()

        verify(insetsController).show(statusBars())
    }

    @Test
    fun `GIVEN the chrome was hidden after the system bars WHEN the chrome is removed THEN the system bars are not shown`() {
        composeRule.runOnIdle { layoutState.hiddenFraction = 1f }
        composeRule.runOnIdle { mode = ChromeMode.Hidden }

        composeRule.runOnIdle { isShown = false }
        composeRule.waitForIdle()

        verify(insetsController, never()).show(anyInt())
    }

    @Test
    fun `WHEN layoutState is replaced THEN system bars are shown for hidden old state and follow the new state`() {
        val oldState = layoutState
        composeRule.runOnIdle { oldState.hiddenFraction = 1f }
        composeRule.waitForIdle()
        verify(insetsController, times(1)).hide(statusBars())

        val newState = ChromeLayoutState()
        composeRule.runOnIdle { layoutState = newState }
        composeRule.waitForIdle()
        verify(insetsController, times(1)).show(statusBars())

        composeRule.runOnIdle { newState.hiddenFraction = 1f }
        composeRule.waitForIdle()
        verify(insetsController, times(2)).hide(statusBars())
    }

    private fun dispatchNavigationBarInsets(insets: Insets) {
        ViewCompat.dispatchApplyWindowInsets(
            composeView,
            WindowInsetsCompat.Builder()
                .setInsets(navigationBars(), insets)
                .setInsetsIgnoringVisibility(navigationBars(), insets)
                .build(),
        )
    }

    private companion object {
        const val NAVIGATION_BAR_INSET = 48
    }
}

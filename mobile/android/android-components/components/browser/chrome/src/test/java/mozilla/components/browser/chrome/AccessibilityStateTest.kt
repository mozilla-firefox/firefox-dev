/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome

import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES
import android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import mozilla.components.browser.chrome.utils.AccessibilityState
import mozilla.components.browser.chrome.utils.rememberAccessibilityState
import mozilla.components.support.test.argumentCaptor
import mozilla.components.support.test.mock
import mozilla.components.support.test.whenever
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class AccessibilityStateTest {

    @get:Rule val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var accessibilityManager: AccessibilityManager

    @Before
    fun setUp() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        accessibilityManager = mock()
        whenever(accessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK)).thenReturn(emptyList())

        context =
            object : ContextWrapper(appContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.ACCESSIBILITY_SERVICE) accessibilityManager else super.getSystemService(name)
            }
    }

    @Test
    fun `GIVEN no services enabled WHEN composed THEN returns false for both states`() {
        var latestState: AccessibilityState? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                latestState = rememberAccessibilityState()
            }
        }

        assertEquals(
            AccessibilityState(
                switchServiceIsEnabled = false,
                touchExplorationIsEnabled = false,
            ),
            latestState,
        )
    }

    @Test
    fun `GIVEN initial composition WHEN touch exploration changes THEN state updates`() {
        val touchListenerCaptor = argumentCaptor<AccessibilityManager.TouchExplorationStateChangeListener>()
        var latestState: AccessibilityState? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                latestState = rememberAccessibilityState()
            }
        }

        verify(accessibilityManager).addTouchExplorationStateChangeListener(touchListenerCaptor.capture())

        whenever(accessibilityManager.isTouchExplorationEnabled).thenReturn(true)
        touchListenerCaptor.value.onTouchExplorationStateChanged(true)
        composeRule.waitForIdle()

        assertEquals(
            AccessibilityState(
                switchServiceIsEnabled = false,
                touchExplorationIsEnabled = true,
            ),
            latestState,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `GIVEN API 33+ WHEN services state listener fires with gesture service THEN switchServiceIsEnabled updates`() {
        val servicesListenerCaptor = argumentCaptor<AccessibilityManager.AccessibilityServicesStateChangeListener>()
        var latestState: AccessibilityState? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                latestState = rememberAccessibilityState()
            }
        }

        verify(accessibilityManager).addAccessibilityServicesStateChangeListener(servicesListenerCaptor.capture())

        val gestureService = createServiceInfo(capabilities = CAPABILITY_CAN_PERFORM_GESTURES)
        whenever(accessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK))
            .thenReturn(listOf(gestureService))

        servicesListenerCaptor.value.onAccessibilityServicesStateChanged(accessibilityManager)
        composeRule.waitForIdle()

        assertEquals(
            AccessibilityState(
                switchServiceIsEnabled = true,
                touchExplorationIsEnabled = false,
            ),
            latestState,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2])
    fun `GIVEN API below 33 WHEN enabled accessibility services setting changes THEN switchServiceIsEnabled updates`() {
        var latestState: AccessibilityState? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                latestState = rememberAccessibilityState()
            }
        }

        val gestureService = createServiceInfo(capabilities = CAPABILITY_CAN_PERFORM_GESTURES)
        whenever(accessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK))
            .thenReturn(listOf(gestureService))

        context.contentResolver.notifyChange(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            null,
        )
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()

        assertEquals(
            AccessibilityState(
                switchServiceIsEnabled = true,
                touchExplorationIsEnabled = false,
            ),
            latestState,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `GIVEN API 33+ WHEN composable is disposed THEN all accessibility listeners are removed`() {
        var showComposable by mutableStateOf(true)
        val touchListenerCaptor = argumentCaptor<AccessibilityManager.TouchExplorationStateChangeListener>()
        val stateListenerCaptor = argumentCaptor<AccessibilityManager.AccessibilityStateChangeListener>()
        val servicesListenerCaptor = argumentCaptor<AccessibilityManager.AccessibilityServicesStateChangeListener>()

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                if (showComposable) {
                    rememberAccessibilityState()
                }
            }
        }

        verify(accessibilityManager).addTouchExplorationStateChangeListener(touchListenerCaptor.capture())
        verify(accessibilityManager).addAccessibilityStateChangeListener(stateListenerCaptor.capture())
        verify(accessibilityManager).addAccessibilityServicesStateChangeListener(servicesListenerCaptor.capture())

        showComposable = false
        composeRule.waitForIdle()

        verify(accessibilityManager).removeTouchExplorationStateChangeListener(touchListenerCaptor.value)
        verify(accessibilityManager).removeAccessibilityStateChangeListener(stateListenerCaptor.value)
        verify(accessibilityManager).removeAccessibilityServicesStateChangeListener(servicesListenerCaptor.value)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2])
    fun `GIVEN API below 33 WHEN composable is disposed THEN ContentObserver is unregistered`() {
        var showComposable by mutableStateOf(true)
        val shadowContentResolver = shadowOf(context.contentResolver)
        val settingUri = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)

        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                if (showComposable) {
                    rememberAccessibilityState()
                }
            }
        }

        assertEquals(1, shadowContentResolver.getContentObservers(settingUri).size)

        showComposable = false
        composeRule.waitForIdle()

        assertEquals(0, shadowContentResolver.getContentObservers(settingUri).size)
    }

    private fun createServiceInfo(capabilities: Int): AccessibilityServiceInfo =
        mock<AccessibilityServiceInfo>().also { whenever(it.capabilities).thenReturn(capabilities) }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

import android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES
import android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * Accessibility services that change how the browser chrome behaves.
 *
 * @property switchServiceIsEnabled Whether a service that performs gestures for the user, like Switch Access, is
 *   enabled.
 * @property touchExplorationIsEnabled Whether touch exploration, used by screen readers like TalkBack, is enabled.
 */
@Immutable
internal data class AccessibilityState(
    val switchServiceIsEnabled: Boolean,
    val touchExplorationIsEnabled: Boolean,
)

/**
 * Returns the current [AccessibilityState], updated whenever accessibility services are turned on or off, including
 * when one service changes while others stay enabled.
 */
@Composable
internal fun rememberAccessibilityState(): AccessibilityState {
    val context = LocalContext.current

    val accessibilityManager =
        remember(context) {
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        }

    var currentState by
        remember(accessibilityManager) {
            mutableStateOf(accessibilityManager.readAccessibilityState())
        }

    DisposableEffect(accessibilityManager, context) {
        val touchListener = AccessibilityManager.TouchExplorationStateChangeListener {
            currentState = accessibilityManager.readAccessibilityState()
        }
        accessibilityManager.addTouchExplorationStateChangeListener(touchListener)

        val stateListener = AccessibilityManager.AccessibilityStateChangeListener {
            currentState = accessibilityManager.readAccessibilityState()
        }
        accessibilityManager.addAccessibilityStateChangeListener(stateListener)

        val servicesListener: AccessibilityManager.AccessibilityServicesStateChangeListener?
        val settingsObserver: ContentObserver?

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            servicesListener = AccessibilityManager.AccessibilityServicesStateChangeListener {
                currentState = accessibilityManager.readAccessibilityState()
            }
            accessibilityManager.addAccessibilityServicesStateChangeListener(servicesListener)
            settingsObserver = null
        } else {
            servicesListener = null
            val handler = Handler(Looper.getMainLooper())
            settingsObserver =
                object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        currentState = accessibilityManager.readAccessibilityState()
                    }
                }
            context.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                false,
                settingsObserver,
            )
        }

        onDispose {
            accessibilityManager.removeTouchExplorationStateChangeListener(touchListener)
            accessibilityManager.removeAccessibilityStateChangeListener(stateListener)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && servicesListener != null) {
                accessibilityManager.removeAccessibilityServicesStateChangeListener(servicesListener)
            }
            if (settingsObserver != null) {
                context.contentResolver.unregisterContentObserver(settingsObserver)
            }
        }
    }

    return currentState
}

private fun AccessibilityManager.readAccessibilityState(): AccessibilityState {
    val activeServices = getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK).orEmpty()
    val hasGestureService = activeServices.any { service ->
        (service.capabilities and CAPABILITY_CAN_PERFORM_GESTURES) != 0
    }

    return AccessibilityState(
        switchServiceIsEnabled = hasGestureService,
        touchExplorationIsEnabled = isTouchExplorationEnabled,
    )
}

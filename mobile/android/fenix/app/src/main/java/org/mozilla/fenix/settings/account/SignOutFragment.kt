/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.settings.account

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.compose.runtime.getValue
import androidx.fragment.compose.content
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import mozilla.components.service.fxa.manager.FxaAccountManager
import org.mozilla.fenix.ext.requireComponents
import org.mozilla.fenix.ext.runIfFragmentIsAttached
import org.mozilla.fenix.theme.FirefoxTheme

class SignOutFragment : AppCompatDialogFragment() {
    private lateinit var accountManager: FxaAccountManager

    private val isSigningOut = MutableStateFlow(false)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        accountManager = requireComponents.backgroundServices.accountManager

        return content {
            val signingOut by isSigningOut.collectAsStateWithLifecycle()
            FirefoxTheme {
                SignOutDialog(
                    isSigningOut = signingOut,
                    onConfirmSignOut = ::signOut,
                    onCancel = ::dismiss,
                    isPerDeviceSyncCopyEnabled = requireComponents.settings.syncPerDeviceEnabled,
                )
            }
        }
    }

    private fun signOut() {
        if (isSigningOut.value) {
            return
        }
        isSigningOut.value = true

        lifecycleScope
            .launch {
                val backgroundServices = requireComponents.backgroundServices
                backgroundServices.accountManagerAvailableQueue.awaitReady()
                backgroundServices.accountAbnormalities.userRequestedLogout()
                accountManager.logout()
            }
            .invokeOnCompletion {
                runIfFragmentIsAttached {
                    if (this.isVisible) {
                        dismiss()
                    }
                }
            }
    }
}

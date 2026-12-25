/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.settings.account

import android.content.Context
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import kotlinx.coroutines.CoroutineScope
import mozilla.components.concept.fetch.Client
import mozilla.components.concept.sync.Profile
import mozilla.components.service.fxa.manager.FxaAccountManager
import org.mozilla.fenix.R
import org.mozilla.fenix.settings.requirePreference

class AccountUiView(
    fragment: PreferenceFragmentCompat,
    private val scope: CoroutineScope,
    private val accountManager: FxaAccountManager,
    private val httpClient: Client,
) {

    private val preferenceSignInPromo =
        fragment.requirePreference<SignInPromoPreference>(R.string.pref_key_sign_in_promo)
    private val preferenceFirefoxAccount = fragment.requirePreference<AccountPreference>(R.string.pref_key_account)
    private val accountErrorCard =
        fragment.requirePreference<AccountErrorPreference>(R.string.pref_key_account_error_card_auth)
    private val accountPreferenceCategory =
        fragment.requirePreference<PreferenceCategory>(R.string.pref_key_account_category)
    private val accountPreferenceUpdater =
        AccountPreferenceUpdater(
            preference = preferenceFirefoxAccount,
            scope = scope,
            httpClient = httpClient,
        )

    /**
     * Updates the UI to reflect current account state. Possible conditions are logged-in without problems, logged-out,
     * and logged-in but needs to re-authenticate.
     */
    fun updateAccountUIState(context: Context, profile: Profile?) {
        val isSignedIn = accountManager.authenticatedAccount() != null

        accountErrorCard.isVisible = isSignedIn && accountManager.accountNeedsReauth()
        preferenceFirefoxAccount.isVisible = isSignedIn
        preferenceSignInPromo.isVisible = !isSignedIn
        accountPreferenceCategory.isVisible = true

        if (isSignedIn) {
            accountPreferenceUpdater.update(context, profile)
        }
    }

    /** Cancel any running coroutine jobs for loading account images. */
    fun cancel() {
        accountPreferenceUpdater.cancel()
    }
}

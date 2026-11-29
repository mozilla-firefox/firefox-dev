/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.samples.compose.browser.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Screen displaying the settings of the browser.
 *
 * @param modifier [Modifier] applied to the screen layout.
 */
@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    Column(modifier) {
        Text("Settings")
    }
}

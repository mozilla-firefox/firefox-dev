/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.samples.compose.browser

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import mozilla.components.compose.base.theme.AcornTheme
import mozilla.components.support.ktx.android.content.isEdgeToEdgeDisabled
import org.mozilla.samples.compose.browser.browser.BrowserScreen
import org.mozilla.samples.compose.browser.ext.components
import org.mozilla.samples.compose.browser.settings.SettingsScreen

/** Ladies and gentleman, the browser. ¯\_(ツ)_/¯ */
class BrowserComposeActivity : AppCompatActivity() {
    companion object {
        const val ROUTE_BROWSER = "browser"
        const val ROUTE_SETTINGS = "settings"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isEdgeToEdgeDisabled()) {
            WindowCompat.enableEdgeToEdge(window)
            val isNightMode =
                resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !isNightMode
                isAppearanceLightNavigationBars = !isNightMode
            }
        }

        setContent {
            val navController = rememberNavController()

            AcornTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    // The browser screen handles the system bars insets itself.
                    NavHost(navController, startDestination = ROUTE_BROWSER) {
                        composable(ROUTE_BROWSER) { BrowserScreen(navController) }
                        composable(ROUTE_SETTINGS) { SettingsScreen(Modifier.padding(innerPadding)) }
                    }
                }
            }
        }

        components.fxSuggestIngestionScheduler.startPeriodicIngestion()
    }
}

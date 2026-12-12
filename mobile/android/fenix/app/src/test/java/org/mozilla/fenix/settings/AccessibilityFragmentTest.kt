/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.concept.engine.DefaultSettings
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.fenix.settings.AccessibilityFragment.SettingStorageDelegate
import org.mozilla.fenix.utils.Settings

@RunWith(AndroidJUnit4::class)
class AccessibilityFragmentTest {
    private lateinit var settings: Settings
    private lateinit var engineSettings: DefaultSettings
    private var reloadCount = 0
    private lateinit var delegate: SettingStorageDelegate

    @Before
    fun setup() {
        settings = Settings(testContext)
        engineSettings = DefaultSettings(fontInflationEnabled = true)
        reloadCount = 0
        delegate =
            SettingStorageDelegate(
                settings = settings,
                engineSettings = engineSettings,
                reloadPage = { reloadCount++ },
            )
    }

    @Test
    fun `WHEN automatic font sizing is turned off THEN it is saved, font inflation is disabled and the page reloads`() {
        delegate.onAutoSizeChanged(false)

        assertFalse(settings.shouldUseAutoSize)
        assertEquals(false, engineSettings.fontInflationEnabled)
        assertEquals(1, reloadCount)
    }

    @Test
    fun `WHEN automatic font sizing is turned on THEN it is saved, font inflation is enabled and the page reloads`() {
        settings.shouldUseAutoSize = false
        engineSettings.fontInflationEnabled = false

        delegate.onAutoSizeChanged(true)

        assertTrue(settings.shouldUseAutoSize)
        assertEquals(true, engineSettings.fontInflationEnabled)
        assertEquals(1, reloadCount)
    }

    @Test
    fun `WHEN the font size factor changes THEN it is saved and the page reloads`() {
        delegate.onFontSizeFactorChanged(1.8f)

        assertEquals(1.8f, settings.fontSizeFactor)
        assertEquals(1, reloadCount)
    }

    @Test
    fun `WHEN forced zoom changes THEN it is saved without reloading the page`() {
        delegate.onForceZoomChanged(true)

        assertTrue(settings.forceEnableZoom)
        assertEquals(0, reloadCount)
    }
}

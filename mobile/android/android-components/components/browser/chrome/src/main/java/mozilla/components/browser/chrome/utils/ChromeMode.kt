/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.chrome.utils

/** How the browser chrome host shows its bars and frames the engine view. */
internal enum class ChromeMode {
    /** No chrome is shown, the engine view fills the browsing area. */
    Hidden,

    /** All bars are shown and can't be scrolled so the engine view is resized to fit between them. */
    Fixed,

    /** All bars are shown and can be scrolled off-screen with the engine view. */
    Dynamic,

    /**
     * All bars are shown and can be scrolled off-screen but this behavior is disabled temporarily. Part of the engine
     * view can be obstructed while dynamic bars are forced to show.
     */
    DynamicShowing;

    /** Whether the bars can be scrolled off-screen in this mode, even if only later. */
    val isDynamic
        get() = this == Dynamic || this == DynamicShowing
}

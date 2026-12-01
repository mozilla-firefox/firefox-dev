/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import mozilla.components.browser.state.state.SessionState

/** A composable [WebContent] shows instead of the web content of a tab, see `WebContent`'s `internalPages`. */
typealias InternalPage = @Composable InternalPageScope.(tab: SessionState) -> Unit

/** Scope of an [InternalPage]. */
@Stable
interface InternalPageScope {
    /**
     * Tells that the page shows the content it should be represented by, for example once its data loaded, even if that
     * data is empty. Call it again when that content changes. [WebContentState.captureThumbnail] captures the page once
     * a frame drawn after the first call shows it, so a capture requested in the same frame as the call captures
     * nothing. [WebContentState.contentReady] gets a new value when the next frame showing the page is drawn after each
     * call (several calls before a frame give one value); after something invalidates what [WebContent] shows (the
     * lifecycle stopping and starting, or the tab losing its engine session), a ready page reports ready again after
     * its next draw without a new call. Switching tabs, or showing another URL or page, composes a new page that
     * reports ready again from its own effects. Call it on the main thread, from an effect or a callback, not during
     * composition.
     */
    fun onContentReady()
}

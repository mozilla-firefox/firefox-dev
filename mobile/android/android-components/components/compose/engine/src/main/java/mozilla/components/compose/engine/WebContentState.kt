/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import mozilla.components.concept.engine.EngineView

/** State shared between [WebContent] and its parents, such as browser chrome hosts. */
@Stable
class WebContentState {
    /** The [EngineView] rendering the web content, or null while [WebContent] is not composed. */
    var engineView: EngineView? by mutableStateOf(null)
        internal set
}

/** Creates and remembers a [WebContentState] across compositions. */
@Composable fun rememberWebContentState(): WebContentState = remember { WebContentState() }

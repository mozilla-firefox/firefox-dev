/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.content.Context
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.filterNotNull
import mozilla.components.browser.state.action.ContentAction
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.browser.thumbnails.facts.BrowserThumbnailsFacts
import mozilla.components.support.base.Component
import mozilla.components.support.base.facts.Action
import mozilla.components.support.base.facts.Fact
import mozilla.components.support.base.facts.collect
import mozilla.components.support.ktx.android.content.isOSOnLowMemory

/**
 * Keeps the thumbnails of the tabs shown by a [WebContent] using [contentState]: while the lifecycle is at least
 * STARTED, captures what it shows each time it is ready ([WebContentState.contentReady]), including content that became
 * ready before, and dispatches [ContentAction.UpdateThumbnailAction], so `ThumbnailsMiddleware` can store it. Skips
 * captures when the OS is low on memory. Returns a [WebContentThumbnails] to request more captures, for example when
 * opening the tabs tray.
 */
@Composable
fun rememberWebContentThumbnails(contentState: WebContentState, store: BrowserStore): WebContentThumbnails {
    val context = LocalContext.current.applicationContext
    val thumbnails = remember(context, contentState, store) { WebContentThumbnails(context, contentState, store) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val isStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(thumbnails, isStarted) {
        if (isStarted) {
            contentState.contentReady.filterNotNull().collect { ready -> thumbnails.onContentReady(ready) }
        }
    }
    return thumbnails
}

/** Captures thumbnails of what a [WebContent] shows, see [rememberWebContentThumbnails]. */
@Stable
class WebContentThumbnails
internal constructor(
    private val context: Context,
    private val contentState: WebContentState,
    private val store: BrowserStore,
) {
    @VisibleForTesting internal var testLowMemory = false

    /**
     * Requests a thumbnail of what the [WebContent] shows, dispatched to the store if the capture succeeds. Does
     * nothing when no tab is shown or the internal page shown is not ready yet, and skips the capture when the OS is
     * low on memory. Call it on the main thread.
     *
     * @param trigger why the capture was requested, one of [BrowserThumbnailsFacts.CaptureAttemptedTriggers].
     */
    fun requestScreenshot(trigger: String) {
        if (!contentState.isReadyToCapture()) return

        emitFact(Action.IMPLEMENTATION_DETAIL, BrowserThumbnailsFacts.Items.CAPTURE_ATTEMPTED, value = trigger)
        if (testLowMemory || context.isOSOnLowMemory()) {
            emitCaptureResult(BrowserThumbnailsFacts.CaptureResults.LOW_MEMORY)
            return
        }
        // Local reference: the callback must not capture this, which holds the WebContentState and through it the
        // EngineView.
        val store = this.store
        val startedAt = SystemClock.elapsedRealtime()
        contentState.captureThumbnail { tabId, bitmap ->
            emitFact(
                Action.IMPLEMENTATION_DETAIL,
                BrowserThumbnailsFacts.Items.CAPTURE_DURATION,
                metadata =
                    mapOf(BrowserThumbnailsFacts.MetadataKeys.DURATION_MS to SystemClock.elapsedRealtime() - startedAt),
            )
            if (bitmap == null) {
                emitCaptureResult(BrowserThumbnailsFacts.CaptureResults.NULL_BITMAP)
                return@captureThumbnail
            }
            if (tabId == null) return@captureThumbnail
            emitCaptureResult(BrowserThumbnailsFacts.CaptureResults.SUCCEEDED)
            store.dispatch(ContentAction.UpdateThumbnailAction(tabId, bitmap))
        }
    }

    internal fun onContentReady(ready: ReadyContent) {
        if (contentState.isCurrent(ready)) {
            requestScreenshot(BrowserThumbnailsFacts.CaptureAttemptedTriggers.LOAD_COMPLETED)
        }
    }
}

private fun emitCaptureResult(result: String) {
    emitFact(Action.IMPLEMENTATION_DETAIL, BrowserThumbnailsFacts.Items.CAPTURE_RESULT, value = result)
}

private fun emitFact(action: Action, item: String, value: String? = null, metadata: Map<String, Any>? = null) {
    Fact(Component.BROWSER_THUMBNAILS, action, item, value, metadata).collect()
}

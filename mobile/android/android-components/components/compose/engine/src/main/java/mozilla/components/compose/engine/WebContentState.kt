/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.compose.engine

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineView
import mozilla.components.concept.engine.InputResultDetail

/**
 * State of the web content shown by [WebContent], shared with its parents, such as browser chrome hosts, to follow the
 * scrolling of the web content and configure how the dynamic toolbar overlaps it. Pass it to a single [WebContent] at a
 * time.
 *
 * @param engineView The [EngineView] rendering the web content.
 */
@Stable
class WebContentState(internal val engineView: EngineView) {
    private var dynamicToolbarMaxHeight = -1
    private var verticalClipping = 0
    internal val shown = ShownContent()
    internal var internalPage: InternalPageCapture? = null
    internal var isStarted = false
    private val readyContent = MutableStateFlow<ReadyContent?>(null)

    /**
     * The content [WebContent] shows once it is ready to be captured with [captureThumbnail], or `null` while it is
     * not: a web page that finished loading and painted its first content, or an internal page that reported its
     * content ready (see [InternalPageScope.onContentReady]) and drew it. It is reset to `null` when what is shown
     * changes or the lifecycle stops, and gets a new value each time the content becomes ready again and, for loaded
     * web content and ready internal pages, each time the lifecycle starts. Collect it to keep thumbnails up to date,
     * for example with `rememberWebContentThumbnails`. Collect it in an effect, or with `collectAsState()` to read it
     * in composition: reading `value` directly does not recompose.
     */
    val contentReady: StateFlow<ReadyContent?> = readyContent.asStateFlow()

    /** Vertical scroll deltas of the web content. */
    val verticalScrollDelta: Flow<Float>
        get() = engineView.verticalScrollDelta

    /**
     * How the web content handled the last touch. Read it when handling input: composition is not notified of changes.
     */
    fun getInputResultDetail(): InputResultDetail = engineView.getInputResultDetail()

    /** Whether the web content can scroll up. Read it when handling input: composition is not notified of changes. */
    fun canScrollVerticallyUp(): Boolean = engineView.canScrollVerticallyUp()

    /** Whether the web content can scroll down. Read it when handling input: composition is not notified of changes. */
    fun canScrollVerticallyDown(): Boolean = engineView.canScrollVerticallyDown()

    /**
     * Sets the maximum height of the dynamic toolbar, see [EngineView.setDynamicToolbarMaxHeight]. This resets the
     * vertical clipping to 0.
     */
    fun setDynamicToolbarMaxHeight(height: Int) {
        if (height == dynamicToolbarMaxHeight) return
        dynamicToolbarMaxHeight = height
        verticalClipping = 0
        engineView.setDynamicToolbarMaxHeight(height)
    }

    /** Sets how much of the web content the dynamic toolbar covers, see [EngineView.setVerticalClipping]. */
    fun setVerticalClipping(clippingHeight: Int) {
        if (clippingHeight == verticalClipping) return
        verticalClipping = clippingHeight
        engineView.setVerticalClipping(clippingHeight)
    }

    /** Marks what is shown for [tabId] as ready. */
    internal fun markContentReady(tabId: String) {
        readyContent.value = ReadyContent(tabId, shown.generation)
    }

    /**
     * What is shown changed: results of captures started before are dropped and the content is not ready until it
     * reports it again; a ready internal page reports it again after its next draw while started.
     */
    internal fun invalidateShownContent() {
        shown.generation++
        readyContent.value = null
        internalPage?.rearm()
    }

    /** The id of the tab currently shown, or `null` when nothing is shown. */
    internal fun shownTabId(): String? {
        val page = internalPage
        return if (page != null) page.tabId.takeIf { isStarted } else shown.tabId
    }

    /** Whether [ready] still describes what is shown. */
    internal fun isCurrent(ready: ReadyContent): Boolean =
        ready.generation == shown.generation && ready.tabId == shownTabId()

    /** Whether [captureThumbnail] can capture something now: a tab is shown and, for an internal page, it is ready. */
    internal fun isReadyToCapture(): Boolean = internalPage?.let { isStarted && it.isReady } ?: (shown.tabId != null)

    /**
     * Captures a thumbnail of what [WebContent] shows: the internal page when one is shown, otherwise the web content
     * of the [EngineView] (see [EngineView.captureThumbnail]). [onFinish] is called once on the main thread with the id
     * of the tab shown when the capture started and the bitmap, or a `null` bitmap if the capture failed, the internal
     * page did not report its content ready yet (see [InternalPageScope.onContentReady]), or [WebContent] showed
     * something else by the time it finished: another tab, another page or load of the same tab, or the web content
     * instead of an internal page or the reverse. The tab id is `null`, and nothing is captured, when [WebContent]
     * shows no tab: no tab, a crashed tab, the lifecycle below `STARTED` (internal pages included), or web content
     * whose engine session is not linked yet. Internal pages are captured while started and ready, whether or not the
     * engine session exists yet. The bitmap is a software bitmap the caller owns. [onFinish] may be called before
     * `captureThumbnail` returns. Call it on the main thread.
     */
    fun captureThumbnail(onFinish: (tabId: String?, bitmap: Bitmap?) -> Unit) {
        val shown = this.shown // local: the callbacks must not capture this state, which holds the EngineView
        val tabId = shownTabId()
        val generation = shown.generation
        val page = internalPage
        when {
            tabId == null -> onFinish(null, null)
            page != null -> captureInternalPage(page, shown, generation, onFinish)
            else ->
                engineView.captureThumbnail { bitmap ->
                    onFinish(tabId, bitmap?.takeIf { shown.generation == generation })
                }
        }
    }
}

/**
 * Content of the tab [tabId] that [WebContent] shows and that became ready to be captured, see
 * [WebContentState.contentReady]. Each readiness is a new instance.
 */
class ReadyContent internal constructor(val tabId: String, internal val generation: Int)

/**
 * What [WebContent] shows, without references to views or layers so that capture callbacks can hold it. [tabId] is the
 * tab the [EngineView] renders; [generation] changes whenever what is shown changes.
 */
internal class ShownContent {
    var tabId: String? = null
    var generation = 0
}

/** An internal page shown by [WebContent] for the tab [tabId], drawn into [layer]. */
internal class InternalPageCapture(val tabId: String, val layer: GraphicsLayer, val scope: CoroutineScope) :
    InternalPageScope {
    /** Incremented by [onContentReady]; read while drawing, so a call makes the page draw again. */
    var readyRequests by mutableIntStateOf(0)

    /** Incremented by [rearm]; read while drawing, so an invalidation makes a ready page draw and re-mark ready. */
    var redrawRequests by mutableIntStateOf(0)

    /** The [readyRequests] value last drawn. */
    var drawnReadyRequests = 0

    /** Whether content reported ready was drawn into [layer]. */
    var isReady = false

    /** Whether the next non-empty draw should mark the page ready. */
    var pendingReady = false

    override fun onContentReady() {
        readyRequests++
    }

    /** Schedules a ready page to mark itself ready again after the next draw. */
    fun rearm() {
        if (isReady) {
            pendingReady = true
            // Called from AndroidView's update, whose reads are observed.
            Snapshot.withoutReadObservation { redrawRequests++ }
        }
    }
}

private fun captureInternalPage(
    page: InternalPageCapture,
    shown: ShownContent,
    generation: Int,
    onFinish: (tabId: String?, bitmap: Bitmap?) -> Unit,
) {
    if (!page.isReady || page.layer.isReleased) {
        onFinish(page.tabId, null)
        return
    }
    var bitmap: Bitmap? = null
    // UNDISPATCHED: the readback is synchronous on API 28+ and Robolectric, asynchronous on API 26-27. The generation
    // check drops a result that finishes after the page changed.
    page.scope
        .launch(start = CoroutineStart.UNDISPATCHED) {
            bitmap =
                try {
                    page.layer.toImageBitmap().asAndroidBitmap().toSoftwareBitmap()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    null // the layer was released
                }
        }
        .invokeOnCompletion { onFinish(page.tabId, bitmap?.takeIf { shown.generation == generation }) }
}

/** On API 28+ layers are read back into HARDWARE bitmaps, which cannot be read or drawn into software canvases. */
private fun Bitmap.toSoftwareBitmap(): Bitmap? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && config == Bitmap.Config.HARDWARE) {
        val copy: Bitmap? = copy(Bitmap.Config.ARGB_8888, false)
        recycle()
        copy
    } else {
        this
    }

/** Creates and remembers a [WebContentState] with an [EngineView] created by [engine]. */
@Composable
fun rememberWebContentState(engine: Engine): WebContentState {
    val context = LocalContext.current
    return remember(engine, context) { WebContentState(engine.createView(context)) }
}

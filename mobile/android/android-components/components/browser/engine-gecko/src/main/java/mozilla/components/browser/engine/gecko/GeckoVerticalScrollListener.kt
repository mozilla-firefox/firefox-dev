/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.browser.engine.gecko

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.CompositorScrollDelegate
import org.mozilla.geckoview.GeckoSession.ScrollPositionUpdate

/**
 * Delegate for observing scroll related updates from a given [GeckoSession] and exposing this data through
 * [scrollYPosition] and [scrollYDeltas] flows.
 */
@OptIn(ExperimentalCoroutinesApi::class) // for flatMapLatest
internal class GeckoVerticalScrollListener(private val dispatcher: CoroutineDispatcher = Dispatchers.Main) {
    private var updatesScope: CoroutineScope? = null
    private val currentGeckoSession = MutableStateFlow<GeckoSession?>(null)

    @VisibleForTesting internal var lastUpdate: ScrollPositionUpdate? = null

    private val _scrollYPosition = MutableStateFlow(0f)
    private val _scrollYDeltas =
        MutableSharedFlow<Float>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    /** Running flow of the current scroll position in pixels. */
    val scrollYPosition: StateFlow<Float> = _scrollYPosition.asStateFlow()

    /** Running flow of scroll deltas in pixels caused by user interaction. */
    val scrollYDeltas: Flow<Float> = _scrollYDeltas.asSharedFlow()

    /** Start observing [geckoSession] for scroll related updates. */
    fun observe(geckoSession: GeckoSession) {
        if (currentGeckoSession.value != geckoSession) {
            lastUpdate = null
        }
        if (updatesScope?.isActive != true) {
            updatesScope = CoroutineScope(dispatcher)
            startCollectors()
        }
        currentGeckoSession.value = geckoSession
    }

    /** Stops observing the current session and resets the scroll position to 0f. */
    fun release() {
        lastUpdate = null
        currentGeckoSession.value = null
        updatesScope?.cancel()

        _scrollYPosition.value = 0f
    }

    /** Whether the observed page can scroll further down, or `null` if no valid scroll range is known yet. */
    fun canScrollDown(): Boolean? = lastUpdate?.let { u ->
        if (u.maxScrollY.isNaN()) null else (u.maxScrollY - u.scrollY) * u.zoom >= EDGE_TOLERANCE_PX
    }

    /** Whether the observed page can scroll further up, or `null` if no scroll position is known yet. */
    fun canScrollUp(): Boolean? = lastUpdate?.let { it.scrollY * it.zoom >= EDGE_TOLERANCE_PX }

    private fun startCollectors() {
        val scope = updatesScope ?: return

        currentGeckoSession
            .filterNotNull()
            .flatMapLatest { session ->
                flow {
                    var previous: ScrollPositionUpdate? = null
                    callbackFlow {
                        val delegate = CompositorScrollDelegate {
                            if (currentGeckoSession.value == session) {
                                lastUpdate = it
                            }
                            trySend(it)
                        }
                        session.compositorScrollDelegate = delegate
                        awaitClose { session.compositorScrollDelegate = null }
                    }
                        .collect { current ->
                            _scrollYPosition.value = current.scrollY * current.zoom
                            val last = previous
                            previous = current
                            // Only report deltas from user scrolls, not while zooming in/out.
                            if (
                                last != null &&
                                    current.source == ScrollPositionUpdate.SOURCE_USER_INTERACTION &&
                                    current.zoom == last.zoom
                            ) {
                                emit((current.scrollY - last.scrollY) * current.zoom)
                            }
                        }
                }
            }
            .filter { it != 0f }
            .onEach { _scrollYDeltas.emit(it) }
            .launchIn(scope)
    }

    companion object {
        private const val EDGE_TOLERANCE_PX = 1f
    }
}

private class CompositorScrollDelegate(private val scrollUpdatesCallback: (ScrollPositionUpdate) -> Unit) :
    CompositorScrollDelegate {
    override fun onScrollChanged(session: GeckoSession, update: ScrollPositionUpdate) {
        scrollUpdatesCallback(update)
    }
}

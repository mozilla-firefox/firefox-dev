/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.crashes

import android.content.Context
import android.util.AttributeSet
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AbstractComposeView
import org.mozilla.fenix.theme.FirefoxTheme

/**
 * View shown when a tab crashes. Intended to entirely overlay an EngineView. This will allow users to close or restore
 * the current tab while optionally send all reports for non-fatal crashes or dismiss them.
 */
class CrashContentView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AbstractComposeView(context, attrs, defStyleAttr) {
    @VisibleForTesting internal lateinit var controller: CrashReporterController

    @VisibleForTesting internal var showSendReportCheckbox by mutableStateOf(false)

    @VisibleForTesting internal var sendReportChecked by mutableStateOf(false)

    /**
     * Show this `View`.
     *
     * @param controller [CrashReporterController] delegated for all user interactions with this `View`.
     */
    fun show(controller: CrashReporterController) {
        this.controller = controller
        // Update the checkbox state on every show(), so that the preference does not
        // go stale for multiple crashes in the same session.
        showSendReportCheckbox = controller.isCrashReportCheckboxVisible()
        sendReportChecked = controller.isCrashReportCheckboxInitiallyChecked()
        visibility = VISIBLE
    }

    /** Remove this View from layout. */
    fun hide() {
        visibility = GONE
    }

    @VisibleForTesting
    internal fun onRestoreClick() {
        controller.handleCloseAndRestore(sendReportChecked)
    }

    @VisibleForTesting
    internal fun onCloseClick() {
        controller.handleCloseAndRemove(sendReportChecked)
    }

    @Composable
    override fun Content() {
        FirefoxTheme {
            TabCrashedScreen(
                showSendReportCheckbox = showSendReportCheckbox,
                sendReportChecked = sendReportChecked,
                onSendReportCheckedChange = { sendReportChecked = it },
                onRestoreClick = ::onRestoreClick,
                onCloseClick = ::onCloseClick,
            )
        }
    }
}

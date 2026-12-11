/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.crashes

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import mozilla.components.compose.base.annotation.FlexibleWindowPreview
import mozilla.components.compose.base.button.FilledButton
import mozilla.components.compose.base.button.OutlinedButton
import mozilla.components.compose.base.theme.PreviewThemeProvider
import mozilla.components.compose.base.theme.Theme
import org.mozilla.fenix.R
import org.mozilla.fenix.theme.FirefoxTheme

private const val IMAGE_WIDTH_FRACTION = 0.8f
private const val CHECKBOX_WIDTH_FRACTION = 0.9f
private const val BUTTON_WIDTH_FRACTION = 0.4f

/** Test tags for [TabCrashedScreen]. */
object TabCrashedScreenTestTags {
    const val IMAGE = "tab_crashed_screen.image"
    const val SEND_REPORT_CHECKBOX = "tab_crashed_screen.send_report_checkbox"
    const val RESTORE_BUTTON = "tab_crashed_screen.restore_button"
    const val CLOSE_BUTTON = "tab_crashed_screen.close_button"
}

/**
 * Screen shown in place of the web content when a tab crashes.
 *
 * @param showSendReportCheckbox Whether to show the "send crash report" checkbox.
 * @param sendReportChecked Whether the "send crash report" checkbox is checked.
 * @param onSendReportCheckedChange Invoked when the "send crash report" checkbox is toggled.
 * @param onRestoreClick Invoked when the restore tab button is clicked.
 * @param onCloseClick Invoked when the close tab button is clicked.
 * @param modifier [Modifier] to be applied to the layout.
 */
@Composable
fun TabCrashedScreen(
    showSendReportCheckbox: Boolean,
    sendReportChecked: Boolean,
    onSendReportCheckedChange: (Boolean) -> Unit,
    onRestoreClick: () -> Unit,
    onCloseClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        BoxWithConstraints {
            val buttonWidth = maxWidth * BUTTON_WIDTH_FRACTION

            Column(
                modifier = Modifier.align(Alignment.TopCenter).padding(top = FirefoxTheme.layout.space.static500),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.fenix_error_1),
                    contentDescription = null,
                    modifier =
                        Modifier.fillMaxWidth(IMAGE_WIDTH_FRACTION)
                            .height(120.dp)
                            .testTag(TabCrashedScreenTestTags.IMAGE),
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.tab_crash_title_2, stringResource(R.string.app_name)),
                    modifier = Modifier.width(300.dp),
                    style = FirefoxTheme.typography.headline5,
                    fontWeight = FontWeight.Bold,
                )
            }

            Column(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = FirefoxTheme.layout.space.static300),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (showSendReportCheckbox) {
                    SendReportCheckbox(checked = sendReportChecked, onCheckedChange = onSendReportCheckedChange)

                    Spacer(modifier = Modifier.height(FirefoxTheme.layout.space.static100))
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = FirefoxTheme.layout.space.static300),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    OutlinedButton(
                        text = stringResource(R.string.tab_crash_close),
                        modifier =
                            Modifier.width(buttonWidth).height(48.dp).testTag(TabCrashedScreenTestTags.CLOSE_BUTTON),
                        onClick = onCloseClick,
                    )

                    FilledButton(
                        text = stringResource(R.string.tab_crash_restore),
                        modifier =
                            Modifier.width(buttonWidth).height(48.dp).testTag(TabCrashedScreenTestTags.RESTORE_BUTTON),
                        onClick = onRestoreClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun SendReportCheckbox(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier =
            Modifier.fillMaxWidth(CHECKBOX_WIDTH_FRACTION)
                .height(48.dp)
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
                .testTag(TabCrashedScreenTestTags.SEND_REPORT_CHECKBOX),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)

        Text(
            text = stringResource(R.string.tab_crash_send_report),
            modifier = Modifier.padding(start = FirefoxTheme.layout.space.static50),
            style = FirefoxTheme.typography.body1,
        )
    }
}

@FlexibleWindowPreview
@Composable
private fun TabCrashedScreenPreview(@PreviewParameter(PreviewThemeProvider::class) theme: Theme) {
    FirefoxTheme(theme) {
        TabCrashedScreen(
            showSendReportCheckbox = true,
            sendReportChecked = true,
            onSendReportCheckedChange = {},
            onRestoreClick = {},
            onCloseClick = {},
        )
    }
}

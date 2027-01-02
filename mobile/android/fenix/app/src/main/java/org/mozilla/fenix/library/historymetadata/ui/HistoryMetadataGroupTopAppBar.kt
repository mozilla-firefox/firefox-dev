/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.library.historymetadata.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import mozilla.components.compose.base.theme.ThemedValue
import mozilla.components.compose.base.theme.ThemedValueProvider
import mozilla.components.compose.base.topappbar.TopAppBar
import mozilla.components.compose.base.topappbar.TopAppBarIconButton
import mozilla.components.ui.icons.R as iconsR
import org.mozilla.fenix.R
import org.mozilla.fenix.browser.browsingmode.BrowsingMode
import org.mozilla.fenix.library.ui.LibraryMultiSelectMenu
import org.mozilla.fenix.theme.FirefoxTheme

/**
 * The top app bar of the history search group screen.
 *
 * @param title The search term of the group.
 * @param selectedItemCount The number of selected items. Multi-select mode is shown when greater than zero.
 * @param onNavigateUp Invoked when the navigate up button is clicked.
 * @param onDeleteAll Invoked when the delete history button is clicked.
 * @param onShare Invoked when the share button is clicked in multi-select mode.
 * @param onOpenInNewTabs Invoked with the [BrowsingMode] to use when the open in new tab or open in private tab menu
 *   item is clicked in multi-select mode.
 * @param onDelete Invoked when the delete menu item is clicked in multi-select mode.
 */
@Composable
internal fun HistoryMetadataGroupTopAppBar(
    title: String,
    selectedItemCount: Int,
    onNavigateUp: () -> Unit,
    onDeleteAll: () -> Unit,
    onShare: () -> Unit,
    onOpenInNewTabs: (BrowsingMode) -> Unit,
    onDelete: () -> Unit,
) {
    val isInSelectionMode = selectedItemCount > 0

    TopAppBar(
        title = title,
        onNavigateUp = onNavigateUp,
        selectionTitle = stringResource(R.string.history_multi_select_title, selectedItemCount),
        isInSelectionMode = isInSelectionMode,
        trailingActions = {
            if (isInSelectionMode) {
                TopAppBarIconButton(
                    iconRes = iconsR.drawable.mozac_ic_share_android_24,
                    contentDescription = stringResource(R.string.browser_menu_share),
                    onClick = onShare,
                )

                LibraryMultiSelectMenu(
                    onOpenInNewTab = { onOpenInNewTabs(BrowsingMode.Normal) },
                    onOpenInPrivateTab = { onOpenInNewTabs(BrowsingMode.Private) },
                    onDelete = onDelete,
                )
            } else {
                TopAppBarIconButton(
                    iconRes = iconsR.drawable.mozac_ic_delete_24,
                    contentDescription = stringResource(R.string.history_delete_all),
                    onClick = onDeleteAll,
                )
            }
        },
    )
}

private class HistoryMetadataGroupTopAppBarPreviewParameterProvider :
    ThemedValueProvider<Int>(
        baseValues = sequenceOf(0, 2),
        displayNames = listOf("Default", "Items selected"),
    )

@Preview
@Composable
private fun HistoryMetadataGroupTopAppBarPreview(
    @PreviewParameter(HistoryMetadataGroupTopAppBarPreviewParameterProvider::class) selectedItemCount: ThemedValue<Int>
) {
    FirefoxTheme(selectedItemCount.theme) {
        HistoryMetadataGroupTopAppBar(
            title = "mozilla",
            selectedItemCount = selectedItemCount.value,
            onNavigateUp = {},
            onDeleteAll = {},
            onShare = {},
            onOpenInNewTabs = {},
            onDelete = {},
        )
    }
}

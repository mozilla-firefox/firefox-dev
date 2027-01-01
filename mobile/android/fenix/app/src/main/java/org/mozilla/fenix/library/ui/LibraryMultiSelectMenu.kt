/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.library.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import mozilla.components.compose.base.menu.DropdownMenu
import mozilla.components.compose.base.menu.MenuItem
import mozilla.components.compose.base.text.Text as MenuText
import mozilla.components.compose.base.topappbar.TopAppBarIconButton
import mozilla.components.ui.icons.R as iconsR
import org.mozilla.fenix.R

/**
 * The overflow menu shown in the top app bar of a library screen in multi-select mode.
 *
 * @param onOpenInNewTab Invoked when the open in new tab menu item is clicked.
 * @param onOpenInPrivateTab Invoked when the open in private tab menu item is clicked.
 * @param onDelete Invoked when the delete menu item is clicked.
 */
@Composable
internal fun LibraryMultiSelectMenu(
    onOpenInNewTab: () -> Unit,
    onOpenInPrivateTab: () -> Unit,
    onDelete: () -> Unit,
) {
    Box {
        var showMenu by remember { mutableStateOf(false) }

        TopAppBarIconButton(
            iconRes = iconsR.drawable.mozac_ic_more_vertical_round_24,
            contentDescription = stringResource(R.string.content_description_menu),
            onClick = { showMenu = true },
        )

        DropdownMenu(
            expanded = showMenu,
            menuItems =
                listOf(
                    MenuItem.TextItem(
                        text = MenuText.Resource(R.string.bookmark_menu_open_in_new_tab_button),
                        onClick = onOpenInNewTab,
                    ),
                    MenuItem.TextItem(
                        text = MenuText.Resource(R.string.bookmark_menu_open_in_private_tab_button),
                        onClick = onOpenInPrivateTab,
                    ),
                    MenuItem.TextItem(
                        text = MenuText.Resource(R.string.bookmark_menu_delete_button),
                        level = MenuItem.FixedItem.Level.Critical,
                        onClick = onDelete,
                    ),
                ),
            onDismissRequest = { showMenu = false },
        )
    }
}

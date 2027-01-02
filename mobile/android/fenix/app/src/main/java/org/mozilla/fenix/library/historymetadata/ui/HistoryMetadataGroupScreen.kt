/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.library.historymetadata.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewParameter
import mozilla.components.compose.base.annotation.FlexibleWindowPreview
import mozilla.components.compose.base.theme.ThemedValue
import mozilla.components.compose.base.theme.ThemedValueProvider
import mozilla.components.concept.storage.HistoryMetadataKey
import org.mozilla.fenix.R
import org.mozilla.fenix.library.history.History
import org.mozilla.fenix.library.history.HistoryItemTimeGroup
import org.mozilla.fenix.library.history.PendingDeletionHistory
import org.mozilla.fenix.library.historymetadata.HistoryMetadataGroupFragmentState
import org.mozilla.fenix.library.historymetadata.fakes.FakeHistoryMetadataGroupInteractor
import org.mozilla.fenix.library.historymetadata.interactor.HistoryMetadataGroupInteractor
import org.mozilla.fenix.theme.FirefoxTheme

internal const val HISTORY_METADATA_GROUP_SCREEN_TEST_TAG = "history_metadata_group_screen"
internal const val HISTORY_METADATA_GROUP_LIST_TEST_TAG = "history_metadata_group_list"
internal const val HISTORY_METADATA_GROUP_ITEM_TEST_TAG = "history_metadata_group_item"

/**
 * The history search group screen.
 *
 * @param title The search term of the group.
 * @param state The [HistoryMetadataGroupFragmentState] to display.
 * @param interactor The [HistoryMetadataGroupInteractor] that handles user interactions.
 */
@Composable
internal fun HistoryMetadataGroupScreen(
    title: String,
    state: HistoryMetadataGroupFragmentState,
    interactor: HistoryMetadataGroupInteractor,
) {
    val selectedItems = state.selectedItems

    Scaffold(
        modifier = Modifier.testTag(HISTORY_METADATA_GROUP_SCREEN_TEST_TAG),
        topBar = {
            HistoryMetadataGroupTopAppBar(
                title = title,
                selectedItemCount = selectedItems.size,
                onNavigateUp = interactor::onNavigateUp,
                onDeleteAll = interactor::onDeleteAll,
                onShare = { interactor.onShareMenuItem(selectedItems) },
                onOpenInNewTabs = interactor::onOpenInNewTabs,
                onDelete = { interactor.onDelete(selectedItems) },
            )
        },
        contentWindowInsets = WindowInsets(),
    ) { paddingValues ->
        HistoryMetadataGroupContent(
            state = state,
            isInSelectionMode = selectedItems.isNotEmpty(),
            interactor = interactor,
            modifier = Modifier.padding(paddingValues),
        )
    }
}

@Composable
private fun HistoryMetadataGroupContent(
    state: HistoryMetadataGroupFragmentState,
    isInSelectionMode: Boolean,
    interactor: HistoryMetadataGroupInteractor,
    modifier: Modifier = Modifier,
) {
    val visibleItems =
        remember(state.items, state.pendingDeletionItems) {
            state.items.filterNot { it.isPendingDeletion(state.pendingDeletionItems) }
        }

    if (visibleItems.isEmpty()) {
        HistoryMetadataGroupEmptyState(modifier = modifier)
    } else {
        HistoryMetadataGroupList(
            items = visibleItems,
            isInSelectionMode = isInSelectionMode,
            interactor = interactor,
            modifier = modifier,
        )
    }
}

private fun History.Metadata.isPendingDeletion(pendingDeletionItems: Set<PendingDeletionHistory>) =
    pendingDeletionItems.any {
        it is PendingDeletionHistory.MetaData && it.key == historyMetadataKey && it.visitedAt == visitedAt
    }

@Composable
private fun HistoryMetadataGroupEmptyState(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.history_empty_message),
            color = MaterialTheme.colorScheme.onSurface,
            style = FirefoxTheme.typography.headline6,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun HistoryMetadataGroupList(
    items: List<History.Metadata>,
    isInSelectionMode: Boolean,
    interactor: HistoryMetadataGroupInteractor,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier =
            modifier.fillMaxSize().testTag(HISTORY_METADATA_GROUP_LIST_TEST_TAG).semantics {
                collectionInfo = CollectionInfo(rowCount = items.size, columnCount = 1)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(items = items, key = { _, item -> "${item.historyMetadataKey}-${item.visitedAt}" }) { index, item
            ->
            val toggleSelection = {
                if (item.selected) {
                    interactor.deselect(item)
                } else {
                    interactor.select(item)
                }
            }

            HistoryMetadataGroupItem(
                item = item,
                isInSelectionMode = isInSelectionMode,
                onClick = {
                    if (isInSelectionMode) {
                        toggleSelection()
                    } else {
                        interactor.open(item)
                    }
                },
                onLongClick = toggleSelection,
                onDeleteClick = { interactor.onDelete(setOf(item)) },
                modifier =
                    Modifier.width(FirefoxTheme.layout.size.containerMaxWidth)
                        .testTag("$HISTORY_METADATA_GROUP_ITEM_TEST_TAG.${item.url}")
                        .semantics {
                            collectionItemInfo =
                                CollectionItemInfo(
                                    rowIndex = index,
                                    rowSpan = 1,
                                    columnIndex = 0,
                                    columnSpan = 1,
                                )
                        },
            )
        }
    }
}

private class HistoryMetadataGroupScreenPreviewParameterProvider :
    ThemedValueProvider<HistoryMetadataGroupFragmentState>(
        baseValues =
            sequenceOf(
                HistoryMetadataGroupFragmentState(items = items, pendingDeletionItems = emptySet()),
                HistoryMetadataGroupFragmentState(
                    items = items.mapIndexed { index, item -> item.copy(selected = index == 1) },
                    pendingDeletionItems = emptySet(),
                ),
                HistoryMetadataGroupFragmentState(items = emptyList(), pendingDeletionItems = emptySet()),
            ),
        displayNames = listOf("Items", "Item selected", "Empty"),
    ) {
    private companion object {
        val items =
            listOf(
                    "https://www.mozilla.org/" to "Mozilla",
                    "https://developer.mozilla.org/" to "MDN Web Docs",
                    "https://support.mozilla.org/" to "Mozilla Support",
                )
                .mapIndexed { index, (url, title) ->
                    History.Metadata(
                        position = index,
                        title = title,
                        url = url,
                        visitedAt = index.toLong(),
                        historyTimeGroup = HistoryItemTimeGroup(timestamp = 0),
                        totalViewTime = 0,
                        historyMetadataKey = HistoryMetadataKey(url, "mozilla", null),
                    )
                }
    }
}

@FlexibleWindowPreview
@Composable
private fun HistoryMetadataGroupScreenPreview(
    @PreviewParameter(HistoryMetadataGroupScreenPreviewParameterProvider::class)
    state: ThemedValue<HistoryMetadataGroupFragmentState>
) {
    FirefoxTheme(state.theme) {
        HistoryMetadataGroupScreen(
            title = "mozilla",
            state = state.value,
            interactor = FakeHistoryMetadataGroupInteractor(),
        )
    }
}

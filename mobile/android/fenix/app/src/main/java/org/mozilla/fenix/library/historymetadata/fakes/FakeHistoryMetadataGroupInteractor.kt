/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.library.historymetadata.fakes

import org.mozilla.fenix.browser.browsingmode.BrowsingMode
import org.mozilla.fenix.library.history.History
import org.mozilla.fenix.library.historymetadata.interactor.HistoryMetadataGroupInteractor

/** A [HistoryMetadataGroupInteractor] for previews and tests that records every interaction it receives. */
internal class FakeHistoryMetadataGroupInteractor : HistoryMetadataGroupInteractor {
    val opened = mutableListOf<History.Metadata>()
    val selected = mutableListOf<History.Metadata>()
    val deselected = mutableListOf<History.Metadata>()
    val deleted = mutableListOf<Set<History.Metadata>>()
    val shared = mutableListOf<Set<History.Metadata>>()
    val openedInNewTabs = mutableListOf<BrowsingMode>()

    var navigateUpCount = 0
        private set

    var deleteAllCount = 0
        private set

    override fun open(item: History.Metadata) {
        opened.add(item)
    }

    override fun select(item: History.Metadata) {
        selected.add(item)
    }

    override fun deselect(item: History.Metadata) {
        deselected.add(item)
    }

    override fun onBackPressed(items: Set<History.Metadata>): Boolean = false

    override fun onNavigateUp() {
        navigateUpCount++
    }

    override fun onDelete(items: Set<History.Metadata>) {
        deleted.add(items)
    }

    override fun onDeleteAll() {
        deleteAllCount++
    }

    override fun onDeleteAllConfirmed() = Unit

    override fun onShareMenuItem(items: Set<History.Metadata>) {
        shared.add(items)
    }

    override fun onOpenInNewTabs(mode: BrowsingMode) {
        openedInNewTabs.add(mode)
    }
}

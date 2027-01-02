/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.library.historymetadata

import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.spyk
import mozilla.components.concept.storage.HistoryMetadataKey
import mozilla.components.support.test.robolectric.testContext
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.fenix.MockNavHostActivity
import org.mozilla.fenix.R
import org.mozilla.fenix.components.AppStore
import org.mozilla.fenix.ext.components
import org.mozilla.fenix.helpers.lifecycle.TestLifecycleOwner
import org.mozilla.fenix.library.history.History
import org.mozilla.fenix.library.history.HistoryItemTimeGroup
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper.idleMainLooper

@RunWith(AndroidJUnit4::class)
class HistoryMetadataGroupFragmentTest {

    private val activity = Robolectric.buildActivity(MockNavHostActivity::class.java).get()
    private val item =
        History.Metadata(
            position = 0,
            title = "Mozilla",
            url = "https://www.mozilla.org/",
            visitedAt = 0,
            historyTimeGroup = HistoryItemTimeGroup(timestamp = 0),
            totalViewTime = 0,
            historyMetadataKey = HistoryMetadataKey("https://www.mozilla.org/", SEARCH_TERM, null),
        )
    private val store =
        HistoryMetadataGroupFragmentStore(
            HistoryMetadataGroupFragmentState(items = listOf(item), pendingDeletionItems = emptySet())
        )
    private lateinit var fragment: HistoryMetadataGroupFragment

    @Before
    fun setup() {
        every { testContext.components.appStore } returns AppStore()

        fragment =
            spyk(
                HistoryMetadataGroupFragment().apply {
                    arguments = HistoryMetadataGroupFragmentArgs(SEARCH_TERM, arrayOf(item)).toBundle()
                    historyMetadataGroupStore = store
                }
            )
        every { fragment.activity } returns activity
        every { fragment.context } returns testContext
        every { fragment.viewLifecycleOwner } returns TestLifecycleOwner(Lifecycle.State.RESUMED)
    }

    @Test
    fun `WHEN the screen is shown THEN the activity title is the search term`() {
        showScreen()

        assertEquals(SEARCH_TERM, activity.title)
    }

    @Test
    fun `WHEN the selection changes THEN the activity title follows it`() {
        showScreen()

        store.dispatch(HistoryMetadataGroupFragmentAction.Select(item))
        idleMainLooper()
        assertEquals(testContext.getString(R.string.history_multi_select_title, 1), activity.title)

        store.dispatch(HistoryMetadataGroupFragmentAction.DeselectAll)
        idleMainLooper()
        assertEquals(SEARCH_TERM, activity.title)
    }

    @Test
    fun `WHEN the screen is left THEN the activity title is the app name`() {
        showScreen()

        fragment.onDetach()

        assertEquals(testContext.getString(R.string.app_name), activity.title)
    }

    private fun showScreen() {
        fragment.onViewCreated(View(testContext), null)
        idleMainLooper()
    }

    private companion object {
        const val SEARCH_TERM = "mozilla"
    }
}

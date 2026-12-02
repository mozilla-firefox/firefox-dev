/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.trackingprotection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import mozilla.components.compose.base.BottomSheetHandle
import mozilla.components.compose.base.theme.PreviewThemeProvider
import mozilla.components.compose.base.theme.Theme
import mozilla.components.feature.protection.dashboard.TrackerCategory
import mozilla.components.feature.protection.dashboard.TrackerProtectionDashboard
import mozilla.components.feature.protection.dashboard.TrackersBlockedCategory
import mozilla.components.ui.icons.R as iconsR
import org.mozilla.fenix.R
import org.mozilla.fenix.components.appstate.blockedtrackers.TrackerCategoryHosts
import org.mozilla.fenix.theme.FirefoxTheme

/**
 * The trackers protections dashboard styled as a bottom sheet layout.
 *
 * @param totalTrackersBlocked The total number of trackers blocked across visited websites.
 * @param trackersBlockedThisWeek List of the trackers blocked this week.
 * @param earliestTrackingDate the earliest date for which we have information about blocked trackers as a Unix time
 *   stamp.
 * @param trackerCategoryHosts Blocked tracker domains loaded for the selected category, or `null` while loading or when
 *   no category is selected.
 * @param onShowTrackerCategoryDetails Invoked when a category's details view is shown.
 * @param onHideTrackerCategoryDetails Invoked when a category's details view is hidden or disposed.
 * @param onDismiss Callback for when the user dismisses this panel (by pressing system back or from interacting with
 *   the bottom sheet handle).
 */
@Composable
fun ProtectionsDashboardContent(
    totalTrackersBlocked: Int,
    trackersBlockedThisWeek: List<TrackersBlockedCategory>,
    earliestTrackingDate: Long?,
    trackerCategoryHosts: TrackerCategoryHosts?,
    onShowTrackerCategoryDetails: (TrackerCategory) -> Unit,
    onHideTrackerCategoryDetails: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedCategory by rememberSaveable { mutableStateOf<TrackerCategory?>(null) }
    var hasLoadedCategories by remember { mutableStateOf(trackersBlockedThisWeek.isNotEmpty()) }
    val selected = trackersBlockedThisWeek.firstOrNull { it.category == selectedCategory }

    LaunchedEffect(trackersBlockedThisWeek) {
        hasLoadedCategories = hasLoadedCategories || trackersBlockedThisWeek.isNotEmpty()
        if (hasLoadedCategories && selected == null) {
            selectedCategory = null
        }
    }

    val shownCategory = selected?.category
    DisposableEffect(shownCategory) {
        val category = shownCategory
        category?.let(onShowTrackerCategoryDetails)
        onDispose {
            if (category != null) {
                onHideTrackerCategoryDetails()
            }
        }
    }

    BackHandler {
        if (selected != null) {
            selectedCategory = null
        } else {
            onDismiss()
        }
    }

    val formattedEarliestDate =
        remember(earliestTrackingDate) {
            earliestTrackingDate?.let {
                DateFormat.getDateInstance(DateFormat.LONG).format(Date(it))
            }
        }

    FirefoxTheme {
        val sheetShape =
            MaterialTheme.shapes.extraLarge.copy(
                bottomStart = CornerSize(0.dp),
                bottomEnd = CornerSize(0.dp),
            )

        if (selected == null) {
            ProtectionsDashboardSheet(
                totalTrackersBlocked = totalTrackersBlocked,
                trackersBlockedThisWeek = trackersBlockedThisWeek,
                trackingSinceDate = formattedEarliestDate,
                sheetShape = sheetShape,
                onTrackerCategoryClick = { selectedCategory = it },
                onDismiss = onDismiss,
            )
        } else {
            TrackerCategoryDetailsSheet(
                category = selected,
                hosts = trackerCategoryHosts?.takeIf { it.category == selectedCategory }?.hosts,
                sheetShape = sheetShape,
                onBackButtonClick = { selectedCategory = null },
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun ProtectionsDashboardSheet(
    totalTrackersBlocked: Int,
    trackersBlockedThisWeek: List<TrackersBlockedCategory>,
    trackingSinceDate: String?,
    sheetShape: Shape,
    onTrackerCategoryClick: (TrackerCategory) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier =
            Modifier.fillMaxWidth().clip(sheetShape).forwardDragsToBottomSheet().semantics {
                isTraversalGroup = true
            }
    ) {
        TrackerProtectionDashboard(
            modifier = Modifier.fillMaxWidth().semantics { traversalIndex = 0f },
            appName = stringResource(R.string.firefox),
            totalTrackersBlockedAllTime = totalTrackersBlocked,
            trackingSinceDate = trackingSinceDate,
            totalTrackersBlocked = trackersBlockedThisWeek.sumOf { it.count },
            sitesCount = 0, // We don't yet have an API to get this data from.
            dataSavedMB = null, // We don't yet have an API to get this data from.
            trackersBlocked = trackersBlockedThisWeek,
            onTrackerCategoryClick = onTrackerCategoryClick,
            contentPadding =
                PaddingValues(
                    top = FirefoxTheme.layout.size.static300 // handle height + its top padding
                ),
        )

        BottomSheetHandle(
            onRequestDismiss = onDismiss,
            contentDescription =
                stringResource(R.string.tracker_protections_dashboard_close_handlebar_content_description),
            modifier =
                Modifier.align(Alignment.TopCenter).minimumInteractiveComponentSize().semantics {
                    traversalIndex = 1f
                },
        )
    }
}

@Composable
private fun TrackerCategoryDetailsSheet(
    category: TrackersBlockedCategory,
    hosts: List<String>?,
    sheetShape: Shape,
    onBackButtonClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier =
            Modifier.fillMaxWidth().clip(sheetShape).background(MaterialTheme.colorScheme.surface).semantics {
                isTraversalGroup = true
            }
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().forwardDragsToBottomSheet().semantics { traversalIndex = 1f },
            contentAlignment = Alignment.Center,
        ) {
            BottomSheetHandle(
                onRequestDismiss = onDismiss,
                contentDescription =
                    stringResource(R.string.tracker_protections_dashboard_close_handlebar_content_description),
                modifier = Modifier.minimumInteractiveComponentSize(),
            )
        }

        TrackerCategoryDetails(
            category = category,
            hosts = hosts,
            onBackButtonClick = onBackButtonClick,
        )
    }
}

/**
 * Forwards drags to the hosting `BottomSheetBehavior` via Compose nested-scroll interop, since
 * `rememberNestedScrollInteropConnection` stops the sheet from intercepting drags directly.
 */
@Composable internal fun Modifier.forwardDragsToBottomSheet(): Modifier = verticalScroll(rememberScrollState())

@Preview
@Composable
private fun ProtectionsDashboardContentPreview(@PreviewParameter(PreviewThemeProvider::class) theme: Theme) {
    val trackersBlocked =
        listOf(
            TrackersBlockedCategory(
                icon = iconsR.drawable.mozac_ic_cookies_24,
                name = R.plurals.trackers_blocked_panel_num_cross_site_cookies,
                count = 302,
                category = TrackerCategory.CROSS_SITE_COOKIES,
            ),
            TrackersBlockedCategory(
                icon = iconsR.drawable.mozac_ic_thumbs_down_24,
                name = R.plurals.trackers_blocked_panel_num_social_media_trackers,
                count = 241,
                category = TrackerCategory.SOCIAL_MEDIA_TRACKERS,
            ),
            TrackersBlockedCategory(
                icon = iconsR.drawable.mozac_ic_fingerprinter_24,
                name = R.plurals.trackers_blocked_panel_num_fingerprinters,
                count = 0,
                category = TrackerCategory.FINGERPRINTERS,
            ),
            TrackersBlockedCategory(
                icon = iconsR.drawable.mozac_ic_image_24,
                name = R.plurals.trackers_blocked_panel_num_trackers_2,
                count = 2234,
                category = TrackerCategory.TRACKING_CONTENT,
            ),
        )

    FirefoxTheme(theme) {
        Surface {
            ProtectionsDashboardContent(
                totalTrackersBlocked = 12345,
                trackersBlockedThisWeek = trackersBlocked,
                earliestTrackingDate = 1771797600,
                trackerCategoryHosts = null,
                onShowTrackerCategoryDetails = {},
                onHideTrackerCategoryDetails = {},
                onDismiss = {},
            )
        }
    }
}

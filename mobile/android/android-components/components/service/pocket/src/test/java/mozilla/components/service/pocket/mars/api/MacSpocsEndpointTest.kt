/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.service.pocket.mars.api

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertIs
import mozilla.appservices.adsclient.MozAdsClient
import mozilla.appservices.adsclient.MozAdsClientApiException
import mozilla.appservices.adsclient.MozAdsPlacementRequestWithCount
import mozilla.components.concept.base.crash.CrashReporting
import mozilla.components.service.pocket.helpers.PocketTestResources
import mozilla.components.service.pocket.stories.api.PocketResponse
import mozilla.components.support.test.any
import mozilla.components.support.test.mock
import mozilla.components.support.test.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.verify

@RunWith(AndroidJUnit4::class)
class MacSpocsEndpointTest {

    private val client: MozAdsClient = mock()
    private val crashReporter: CrashReporting = mock()

    @Test
    fun `GIVEN placements in the config WHEN sponsored stories are requested THEN request the spocs for each placement`() {
        val config =
            MarsSpocsRequestConfig(
                placements =
                    listOf(
                        Placement(placement = "placement1", count = 10),
                        Placement(placement = "placement2", count = 5),
                    )
            )
        val expectedRequests =
            listOf(
                MozAdsPlacementRequestWithCount(count = 10u, placementId = "placement1"),
                MozAdsPlacementRequestWithCount(count = 5u, placementId = "placement2"),
            )
        whenever(client.requestSpocAds(mozAdRequests = expectedRequests)).thenReturn(emptyMap())

        MacSpocsEndpoint(client = client, config = config).getSponsoredStories()

        verify(client).requestSpocAds(mozAdRequests = expectedRequests)
    }

    @Test
    fun `GIVEN a successful response WHEN sponsored stories are requested THEN return the spocs of all the placements in order`() {
        val config =
            MarsSpocsRequestConfig(
                placements =
                    listOf(
                        Placement(placement = "placement1", count = 1),
                        Placement(placement = "placement2", count = 1),
                    )
            )
        val spoc1 = PocketTestResources.mozAdsSpoc
        val spoc2 = spoc1.copy(url = "https://mozilla.org", title = "Mozilla")
        whenever(client.requestSpocAds(any(), any()))
            .thenReturn(
                mapOf(
                    "placement2" to listOf(spoc2),
                    "placement1" to listOf(spoc1),
                )
            )

        val result = MacSpocsEndpoint(client = client, config = config).getSponsoredStories()

        assertIs<PocketResponse.Success<MarsSpocsResponse>>(result)
        assertEquals(
            listOf(spoc1.toMarsSpocsResponseItem(), spoc2.toMarsSpocsResponseItem()),
            result.data.spocs,
        )
    }

    @Test
    fun `GIVEN no ads for the placements WHEN sponsored stories are requested THEN return an empty list of spocs`() {
        val config = MarsSpocsRequestConfig(placements = listOf(Placement(placement = "placement1", count = 1)))
        whenever(client.requestSpocAds(any(), any())).thenReturn(emptyMap())

        val result = MacSpocsEndpoint(client = client, config = config).getSponsoredStories()

        assertIs<PocketResponse.Success<MarsSpocsResponse>>(result)
        assertTrue(result.data.spocs.isEmpty())
    }

    @Test
    fun `GIVEN the ads client throws WHEN sponsored stories are requested THEN return a failure and report the exception`() {
        val config = MarsSpocsRequestConfig(placements = listOf(Placement(placement = "placement1", count = 1)))
        val exception = MozAdsClientApiException.Other(reason = "error")
        whenever(client.requestSpocAds(any(), any())).thenThrow(exception)

        val result =
            MacSpocsEndpoint(client = client, config = config, crashReporter = crashReporter).getSponsoredStories()

        assertIs<PocketResponse.Failure<MarsSpocsResponse>>(result)
        verify(crashReporter).recordCrashBreadcrumb(any())
        verify(crashReporter).submitCaughtException(exception)
    }

    @Test
    fun `WHEN mapping a spoc from the ads client THEN map all the fields to the MARS spoc response item`() {
        assertEquals(
            PocketTestResources.marsSpocsResponseItem,
            PocketTestResources.mozAdsSpoc.toMarsSpocsResponseItem(),
        )
    }
}

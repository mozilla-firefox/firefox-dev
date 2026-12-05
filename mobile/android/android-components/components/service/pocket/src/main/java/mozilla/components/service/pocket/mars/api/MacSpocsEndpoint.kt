/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.service.pocket.mars.api

import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import mozilla.appservices.adsclient.MozAdsClient
import mozilla.appservices.adsclient.MozAdsClientApiException
import mozilla.appservices.adsclient.MozAdsPlacementRequestWithCount
import mozilla.appservices.adsclient.MozAdsSpoc
import mozilla.components.concept.base.crash.Breadcrumb
import mozilla.components.concept.base.crash.CrashReporting
import mozilla.components.service.pocket.logger
import mozilla.components.service.pocket.stories.api.PocketResponse

/**
 * Performs requests to retrieve the sponsored stories with the Mozilla Ads Client.
 *
 * @property client The [MozAdsClient] used for requesting the sponsored stories.
 * @property config Configuration for the sponsored stories request.
 * @property crashReporter Optional [CrashReporting] instance used for recording caught exceptions.
 */
internal class MacSpocsEndpoint(
    @get:VisibleForTesting internal val client: MozAdsClient,
    @get:VisibleForTesting internal val config: MarsSpocsRequestConfig,
    private val crashReporter: CrashReporting? = null,
) {
    /**
     * Returns a response containing the sponsored stories for all the requested placements on success.
     *
     * @return a [PocketResponse.Success] with the sponsored stories or a [PocketResponse.Failure] on error.
     */
    @WorkerThread
    fun getSponsoredStories(): PocketResponse<MarsSpocsResponse> {
        val response =
            try {
                val spocs =
                    client.requestSpocAds(
                        mozAdRequests =
                            config.placements.map {
                                MozAdsPlacementRequestWithCount(
                                    count = it.count.toUInt(),
                                    placementId = it.placement,
                                )
                            }
                    )

                MarsSpocsResponse(
                    spocs =
                        config.placements.flatMap { placement ->
                            spocs[placement.placement].orEmpty().map { it.toMarsSpocsResponseItem() }
                        }
                )
            } catch (e: MozAdsClientApiException) {
                val message = "MacSpocsEndpoint - Failed to request sponsored stories from Mozilla Ads client"
                logger.error(message, e)
                crashReporter?.recordCrashBreadcrumb(Breadcrumb(message = message))
                crashReporter?.submitCaughtException(e)
                null
            }

        return PocketResponse.wrap(response)
    }
}

@VisibleForTesting
internal fun MozAdsSpoc.toMarsSpocsResponseItem() =
    MarsSpocsResponseItem(
        format = format,
        url = url,
        callbacks =
            MarsSpocResponseCallbacks(
                clickUrl = callbacks.click,
                impressionUrl = callbacks.impression,
            ),
        imageUrl = imageUrl,
        title = title,
        domain = domain,
        excerpt = excerpt,
        sponsor = sponsor,
        blockKey = blockKey,
        caps =
            MarsSpocFrequencyCaps(
                capKey = caps.capKey,
                day = caps.day.toInt(),
            ),
        ranking =
            MarsSpocRanking(
                priority = ranking.priority.toInt(),
                itemScore = ranking.itemScore.toFloat(),
            ),
    )

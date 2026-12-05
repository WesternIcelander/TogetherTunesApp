package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.api.model.VideoPickResult
import io.siggi.togethertunes.shared.api.model.VideoSearchResult
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Find a music video's server calls (one signed-in account); full builds only (PLAN.md A12). */
interface VideoSearchApi {
    /** `POST /api/items/{id}/video-search`: Find a music video's candidates. */
    suspend fun videoSearch(id: String): List<VideoCandidate>

    /** `POST /api/items/{id}/video-search/pick {videoId}`: imports and links the picked video. */
    suspend fun videoPick(id: String, videoId: String): VideoPickResult
}

/** [VideoSearchApi] over an account's API client ([AccountSession.api]). */
class SessionVideoSearchApi(private val api: ApiClient) : VideoSearchApi {
    constructor(session: AccountSession) : this(session.api)

    private fun itemPath(id: String): String = SessionItemApi.ITEMS_PATH + id.encodeURLPathPart()

    override suspend fun videoSearch(id: String): List<VideoCandidate> =
        api.request(HttpMethod.Post, itemPath(id) + "/video-search", VideoSearchResult.serializer()).candidates

    override suspend fun videoPick(id: String, videoId: String): VideoPickResult = api.request(
        HttpMethod.Post,
        itemPath(id) + "/video-search/pick",
        VideoPickResult.serializer(),
        JsonObject(mapOf("videoId" to JsonPrimitive(videoId))),
    )
}

/** The page of the item's source in the system browser ("Open in browser"), for an item fetched from a link; else null. */
fun sourcePageUrl(source: String, sourceId: String?): String? =
    if (source == ItemSource.YOUTUBE && !sourceId.isNullOrEmpty()) {
        "https://www.youtube.com/watch?v=" + sourceId.encodeURLParameter()
    } else {
        null
    }

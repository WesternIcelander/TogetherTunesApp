package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable

/** Search online's server call (one signed-in account); full builds only (PLAN.md A12). */
fun interface OnlineSearchApi {
    /** `GET /api/youtube/search?q=&limit=`: the online results for [q]. */
    suspend fun onlineSearch(q: String, limit: Int): List<VideoCandidate>
}

/** [OnlineSearchApi] over an account's API client ([AccountSession.api]). */
class SessionOnlineSearchApi(private val api: ApiClient) : OnlineSearchApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun onlineSearch(q: String, limit: Int): List<VideoCandidate> = api.request(
        HttpMethod.Get,
        SessionLibraryApi.withParams(ONLINE_SEARCH_PATH, listOf("q" to q.trim(), "limit" to limit.toString())),
        OnlineResults.serializer(),
    ).items

    @Serializable
    private data class OnlineResults(val items: List<VideoCandidate> = emptyList())

    companion object {
        const val ONLINE_SEARCH_PATH = "/api/youtube/search" // not-ui
    }
}

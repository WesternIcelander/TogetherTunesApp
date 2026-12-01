package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.SearchResult
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable

/** The search's server calls (one signed-in account): the library search and the online search. */
interface SearchApi {
    /**
     * One page of `GET /api/search` (the whole server, the caller's library first) for [q] with [params] (`sort`,
     * `order`), [cursor] (null: the first page) and [limit].
     */
    suspend fun search(q: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<SearchResult>

    /** `GET /api/youtube/search?q=&limit=`: the online results for [q]. */
    suspend fun onlineSearch(q: String, limit: Int): List<VideoCandidate>
}

/** [SearchApi] over an account's API client ([AccountSession.api]). */
class SessionSearchApi(private val api: ApiClient) : SearchApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun search(q: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<SearchResult> =
        api.page(SessionLibraryApi.withParams(SEARCH_PATH, listOf("q" to q.trim()) + params), SearchResult.serializer(), cursor, limit)

    override suspend fun onlineSearch(q: String, limit: Int): List<VideoCandidate> = api.request(
        HttpMethod.Get,
        SessionLibraryApi.withParams(ONLINE_SEARCH_PATH, listOf("q" to q.trim(), "limit" to limit.toString())),
        OnlineResults.serializer(),
    ).items

    @Serializable
    private data class OnlineResults(val items: List<VideoCandidate> = emptyList())

    companion object {
        const val SEARCH_PATH = "/api/search"
        const val ONLINE_SEARCH_PATH = "/api/youtube/search" // not-ui
    }
}

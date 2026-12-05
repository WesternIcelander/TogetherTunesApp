package io.siggi.togethertunes.shared.library

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.SearchResult
import io.siggi.togethertunes.shared.session.AccountSession

/** The search's server calls (one signed-in account). */
interface SearchApi {
    /**
     * One page of `GET /api/search` (the whole server, the caller's library first) for [q] with [params] (`sort`,
     * `order`), [cursor] (null: the first page) and [limit].
     */
    suspend fun search(q: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<SearchResult>
}

/** [SearchApi] over an account's API client ([AccountSession.api]). */
class SessionSearchApi(private val api: ApiClient) : SearchApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun search(q: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<SearchResult> =
        api.page(SessionLibraryApi.withParams(SEARCH_PATH, listOf("q" to q.trim()) + params), SearchResult.serializer(), cursor, limit)

    companion object {
        const val SEARCH_PATH = "/api/search"
    }
}

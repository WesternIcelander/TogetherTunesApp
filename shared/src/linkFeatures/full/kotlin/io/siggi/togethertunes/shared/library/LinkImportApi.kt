package io.siggi.togethertunes.shared.library

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.importYoutube
import io.siggi.togethertunes.shared.api.YoutubeImportEvent
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.coroutines.flow.Flow

/** The server call Add from link makes (one signed-in account); the apps use [SessionLinkImportApi], the tests fakes. */
interface LinkImportApi {
    /**
     * `POST /api/imports/youtube` with the lookup's stages ([ApiClient.importYoutube]): progress events while a new
     * video is looked up, then the result. Failures are thrown as `ApiException`s (`NeedsClassificationException`
     * for an uncategorized video going into the library).
     */
    fun importLink(request: YoutubeImportRequest): Flow<YoutubeImportEvent>
}

/** [LinkImportApi] over an account's API client ([AccountSession.api]). */
class SessionLinkImportApi(private val api: ApiClient) : LinkImportApi {
    constructor(session: AccountSession) : this(session.api)

    override fun importLink(request: YoutubeImportRequest): Flow<YoutubeImportEvent> = api.importYoutube(request)
}

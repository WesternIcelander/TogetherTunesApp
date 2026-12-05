package io.siggi.togethertunes.shared.admin

import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The online video service box's server half (Administration → Settings; the web's `youtubeservice.ts`), full builds
// only (PLAN.md A12).

/** The service's active tool versions (shown with generic labels). */
@Serializable
data class ServiceVersions(
    val ytdlp: String? = null,
    val ytdlpEjs: String? = null,
    val tokenPlugin: String? = null,
    val tokenProvider: String? = null,
    val deno: String? = null,
    val ffmpeg: String? = null,
    val channel: String? = null,
)

@Serializable
data class ServiceProviders(val ready: Int = 0, val total: Int = 0)

@Serializable
data class ServiceLastUpdate(val time: String? = null, val result: String? = null)

/** `GET /api/admin/youtube-service`. */
@Serializable
data class ServiceStatus(
    val configured: Boolean = false,
    val reachable: Boolean = false,
    val error: String? = null,
    val versions: ServiceVersions? = null,
    val providers: ServiceProviders? = null,
    val updating: Boolean? = null,
    val staging: Boolean? = null,
    val lastUpdate: ServiceLastUpdate? = null,
    val activeJobs: Int? = null,
)

/** `POST …/update`. */
@Serializable
data class UpdateStarted(val started: Boolean = false, val reason: String? = null)

/** `GET …/update-log`; no [log] before the first update. */
@Serializable
data class UpdateLog(val log: String? = null, val truncated: Boolean = false)

/** `POST …/test`. */
@Serializable
data class ConnectionTest(
    val url: String? = null,
    val reachable: Boolean = false,
    val tokenAccepted: Boolean? = null,
    val httpStatus: Int? = null,
    val error: String? = null,
)

/** The service box's server calls (`admin.settings`). */
interface ServiceAdminApi {
    /** `GET /api/admin/youtube-service`. */
    suspend fun serviceStatus(): ServiceStatus

    /** `POST /api/admin/youtube-service/update`. */
    suspend fun updateService(): UpdateStarted

    /** `GET /api/admin/youtube-service/update-log`. */
    suspend fun serviceLog(): UpdateLog

    /** `POST /api/admin/youtube-service/test` with the form's unsaved URL and token (each null: the stored one). */
    suspend fun testService(url: String?, token: String?): ConnectionTest
}

/** [ServiceAdminApi] over an account's API client ([AccountSession.api]). */
class SessionServiceAdminApi(private val api: ApiClient) : ServiceAdminApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun serviceStatus(): ServiceStatus = api.request(HttpMethod.Get, SERVICE, ServiceStatus.serializer())

    override suspend fun updateService(): UpdateStarted = api.request(HttpMethod.Post, "$SERVICE/update", UpdateStarted.serializer())

    override suspend fun serviceLog(): UpdateLog = api.request(HttpMethod.Get, "$SERVICE/update-log", UpdateLog.serializer())

    override suspend fun testService(url: String?, token: String?): ConnectionTest {
        val body = buildMap<String, JsonElement> {
            if (url != null) put("url", JsonPrimitive(url))
            if (token != null) put("token", JsonPrimitive(token))
        }
        return api.request(HttpMethod.Post, "$SERVICE/test", ConnectionTest.serializer(), JsonObject(body))
    }

    companion object {
        private const val SERVICE = "/api/admin/youtube-service"
    }
}

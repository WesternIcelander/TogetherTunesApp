package io.siggi.togethertunes.shared.admin

import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Administration's server half (the web's `admin.ts` settings, fonts, card images; `storage.ts`, `fonts.ts`,
// `customcards.ts`, `youtubeservice.ts`; ../plan/docs/api.md#admin): the server calls and their answers. Every route
// needs `admin.settings`; the server checks it (and every value) again.

/** One server setting (`GET /api/admin/settings`); a `secret` has no [value], only [isSet]. */
@Serializable
data class AdminSetting(
    val key: String,
    val group: String = "",
    /** `boolean`, `integer`, `bytes`, `string`, `text`, `enum`, `uploadQuota`, `stringList` or `secret`. */
    val type: String = "string",
    val value: JsonElement? = null,
    val isSet: Boolean? = null,
    val default: JsonElement? = null,
    val options: List<String>? = null,
)

/** `GET` / `PATCH /api/admin/settings`: the settings, those the server changed on top of a patch, and whether personal data can be removed from uploads. */
@Serializable
data class SettingsResponse(
    val items: List<AdminSetting> = emptyList(),
    val adjusted: List<String>? = null,
    val purchaseDataRemoval: Boolean? = null,
)

/** `GET /api/admin/storage`. */
@Serializable
data class StorageStatus(val freeBytes: Long? = null, val totalBytes: Long? = null, val minFreeBytes: Long = 0, val low: Boolean = false)

/** `GET /api/admin/encoding`: what saving an output profile / bitrate would do. */
@Serializable
data class EncodingInfo(val current: String = "", val encoding: String = "", val reencodeItems: Int = 0)

// ---- The online video service box (`youtubeservice.ts`) ----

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

// ---- Card fonts (`fonts.ts`) ----

/** A script font of the manifest. */
@Serializable
data class ScriptFont(
    val id: String,
    val name: String = "",
    val scripts: List<String> = emptyList(),
    val cjkVariant: String? = null,
    val size: Long = 0,
    /** `not_downloaded`, `queued`, `downloading`, `installed` or `failed`. */
    val status: String = "not_downloaded",
    val error: String? = null,
    val retryAt: Long? = null,
)

/** An uploaded font; [value] is what `cards.font` takes. */
@Serializable
data class FontUpload(val id: String, val family: String = "", val size: Long = 0, val value: String = "")

/** A character no available font has. */
@Serializable
data class UncoveredChar(val char: String = "", val codePoint: String = "", val script: String = "", val count: Int = 0, val font: String? = null)

@Serializable
data class FontChoice(val value: String = "", val label: String = "")

@Serializable
data class FontChoices(val bundled: FontChoice = FontChoice(), val system: List<String> = emptyList(), val uploads: List<FontUpload> = emptyList())

/** `GET /api/admin/fonts`. */
@Serializable
data class FontsInfo(
    val cardFont: String = "",
    val autoDownload: Boolean = false,
    val cjkVariant: String = "",
    val fonts: List<ScriptFont> = emptyList(),
    val totalBytes: Long = 0,
    val missingBytes: Long = 0,
    val choices: FontChoices = FontChoices(),
    val uncovered: List<UncoveredChar> = emptyList(),
)

// ---- Custom card images (`customcards.ts`) ----

@Serializable
data class CardImage(val width: Int = 0, val height: Int = 0, val format: String = "", val size: Long = 0, val uploadedAt: Long = 0, val url: String = "")

@Serializable
data class CardWarning(val code: String = "", val message: String = "")

@Serializable
data class CardSize(val width: Int = 0, val height: Int = 0)

/** One screen's card; [server] only in a room's view. */
@Serializable
data class CardScreen(
    val screen: String,
    val label: String = "",
    val image: CardImage? = null,
    val server: CardSize? = null,
    val warnings: List<CardWarning> = emptyList(),
)

@Serializable
data class CardOutput(val profile: String = "", val width: Int = 0, val height: Int = 0)

/** `GET /api/admin/cards` (a room's adds [canEdit] and [applies]). */
@Serializable
data class CardsInfo(
    val output: CardOutput = CardOutput(),
    val screens: List<CardScreen> = emptyList(),
    val canEdit: Boolean? = null,
    val applies: Boolean? = null,
)

/** Administration's server calls for settings, storage, the online video service, fonts and card images (tests pass fakes). */
interface ServerAdminApi {
    /** `GET /api/admin/settings`. */
    suspend fun settings(): SettingsResponse

    /** `PATCH /api/admin/settings` (all or nothing; `null` resets a setting to its default). */
    suspend fun patchSettings(changes: JsonObject): SettingsResponse

    /** `GET /api/admin/storage`. */
    suspend fun storage(): StorageStatus

    /** `GET /api/admin/encoding?profile=&videoBitrateKbps=`. */
    suspend fun encoding(profile: String?, videoBitrateKbps: Long?): EncodingInfo

    /** `GET /api/admin/youtube-service`. */
    suspend fun serviceStatus(): ServiceStatus

    /** `POST /api/admin/youtube-service/update`. */
    suspend fun updateService(): UpdateStarted

    /** `GET /api/admin/youtube-service/update-log`. */
    suspend fun serviceLog(): UpdateLog

    /** `POST /api/admin/youtube-service/test` with the form's unsaved URL and token (each null: the stored one). */
    suspend fun testService(url: String?, token: String?): ConnectionTest

    /** `GET /api/admin/fonts`. */
    suspend fun fonts(): FontsInfo

    /** `POST /api/admin/fonts/scripts/{id}/download`. */
    suspend fun downloadFont(id: String)

    /** `DELETE /api/admin/fonts/scripts/{id}`. */
    suspend fun removeFont(id: String)

    /** `POST /api/admin/fonts/download-all`. */
    suspend fun downloadAllFonts()

    /** `POST /api/admin/fonts/uploads` with the font file as the body. */
    suspend fun uploadFont(bytes: ByteArray, contentType: String): FontUpload

    /** `DELETE /api/admin/fonts/uploads/{id}`. */
    suspend fun deleteFontUpload(id: String)

    /** `GET /api/admin/cards`. */
    suspend fun cards(): CardsInfo

    /** `PUT /api/admin/cards/{screen}` with the PNG or JPEG as the body. */
    suspend fun putCard(screen: String, bytes: ByteArray, contentType: String): CardScreen

    /** `DELETE /api/admin/cards/{screen}`. */
    suspend fun deleteCard(screen: String)

    /** [path] (e.g. a card image's `url`) as an absolute URL on this server. */
    fun absoluteUrl(path: String): String
}

/** [ServerAdminApi] through an account's API client. */
class SessionServerAdminApi(private val api: ApiClient) : ServerAdminApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun settings(): SettingsResponse = api.request(HttpMethod.Get, SETTINGS, SettingsResponse.serializer())

    override suspend fun patchSettings(changes: JsonObject): SettingsResponse = api.request(HttpMethod.Patch, SETTINGS, SettingsResponse.serializer(), changes)

    override suspend fun storage(): StorageStatus = api.request(HttpMethod.Get, "/api/admin/storage", StorageStatus.serializer())

    override suspend fun encoding(profile: String?, videoBitrateKbps: Long?): EncodingInfo {
        val url = URLBuilder("http://localhost/api/admin/encoding")
        if (profile != null) url.parameters["profile"] = profile
        if (videoBitrateKbps != null) url.parameters["videoBitrateKbps"] = videoBitrateKbps.toString()
        return api.request(HttpMethod.Get, url.build().encodedPathAndQuery, EncodingInfo.serializer())
    }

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

    override suspend fun fonts(): FontsInfo = api.request(HttpMethod.Get, FONTS, FontsInfo.serializer())

    override suspend fun downloadFont(id: String) = api.send(HttpMethod.Post, "$FONTS/scripts/" + id.encodeURLPathPart() + "/download")

    override suspend fun removeFont(id: String) = api.send(HttpMethod.Delete, "$FONTS/scripts/" + id.encodeURLPathPart())

    override suspend fun downloadAllFonts() = api.send(HttpMethod.Post, "$FONTS/download-all")

    override suspend fun uploadFont(bytes: ByteArray, contentType: String): FontUpload =
        api.requestBytes(HttpMethod.Post, "$FONTS/uploads", FontUpload.serializer(), bytes, contentType)

    override suspend fun deleteFontUpload(id: String) = api.send(HttpMethod.Delete, "$FONTS/uploads/" + id.encodeURLPathPart())

    override suspend fun cards(): CardsInfo = api.request(HttpMethod.Get, CARDS, CardsInfo.serializer())

    override suspend fun putCard(screen: String, bytes: ByteArray, contentType: String): CardScreen =
        api.requestBytes(HttpMethod.Put, CARDS + "/" + screen.encodeURLPathPart(), CardScreen.serializer(), bytes, contentType)

    override suspend fun deleteCard(screen: String) = api.send(HttpMethod.Delete, CARDS + "/" + screen.encodeURLPathPart())

    override fun absoluteUrl(path: String): String = api.absoluteUrl(path)

    companion object {
        private const val SETTINGS = "/api/admin/settings"
        private const val SERVICE = "/api/admin/youtube-service"
        private const val FONTS = "/api/admin/fonts"
        private const val CARDS = "/api/admin/cards"
    }
}

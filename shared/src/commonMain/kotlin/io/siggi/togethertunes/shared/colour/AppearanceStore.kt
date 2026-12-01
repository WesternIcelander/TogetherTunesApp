package io.siggi.togethertunes.shared.colour

import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** `GET /api/me/settings`: the user's preferences as the server sends them. */
fun interface SettingsSource {
    suspend fun settings(): JsonObject
}

/** [SettingsSource] through an account's API client. */
class ApiSettingsSource(private val api: ApiClient) : SettingsSource {
    override suspend fun settings(): JsonObject = api.request(HttpMethod.Get, SETTINGS_PATH, JsonObject.serializer())

    companion object {
        const val SETTINGS_PATH = "/api/me/settings"
    }
}

/**
 * One account's appearance preferences ([prefs]): the copy kept in [store] (the account's part of the app's prefs)
 * applies at once, also offline and at launch before the server answers; [refresh] asks the server
 * (`GET /api/me/settings`) and keeps its answer. [set] is for the settings screen (A8) after it saved a change.
 */
class AppearanceStore(private val store: KeyValueStore, private val source: SettingsSource) {
    private val mutable = MutableStateFlow(read())

    val prefs: StateFlow<AppearancePrefs> = mutable.asStateFlow()

    /** Asks the server; the answer applies and is kept. A failure keeps what there is (false). */
    suspend fun refresh(): Boolean {
        val answer = try {
            source.settings()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        set(AppearancePrefs.parse(answer))
        return true
    }

    /** [p] applies now and is kept. */
    fun set(p: AppearancePrefs) {
        if (p != mutable.value) mutable.value = p
        store.setQuietly(KEY, p.toJson().toString())
    }

    private fun read(): AppearancePrefs {
        val raw = store.getOrNull(KEY) ?: return AppearancePrefs.DEFAULT
        val o = try {
            Json.parseToJsonElement(raw) as? JsonObject
        } catch (_: Exception) {
            null
        }
        return o?.let(AppearancePrefs::parse) ?: AppearancePrefs.DEFAULT
    }

    companion object {
        /** The key of the kept copy (under the account's prefix). */
        const val KEY = "appearance"
    }
}

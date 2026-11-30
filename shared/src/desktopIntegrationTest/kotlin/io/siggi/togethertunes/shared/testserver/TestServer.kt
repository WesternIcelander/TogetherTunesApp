package io.siggi.togethertunes.shared.testserver

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * The throwaway server `:shared:desktopIntegrationTest` runs (tools/testserver.sh, through the
 * `togethertunes.test-server` build plugin): its base URL and the server fixture's manifest
 * (users alice / bob with passwords, the room, the playlist, item ids by role).
 */
object TestServer {
    val baseUrl: String get() = property("baseUrl").trimEnd('/')

    /** The manifest of `../tools/testenv/` (a copy that belongs to this server's data). */
    val manifest: JsonObject by lazy {
        Json.parseToJsonElement(File(property("manifest")).readText()).jsonObject
    }

    /** Username and password of fixture user `A` (alice, admin) or `B` (bob). */
    fun user(key: String): Pair<String, String> {
        val u = manifest["users"]?.jsonObject?.get(key)?.jsonObject ?: error("no user $key in the manifest")
        return u.getValue("username").jsonPrimitive.content to u.getValue("password").jsonPrimitive.content
    }

    private val tokenLock = Mutex()
    private val tokens = HashMap<String, String>()

    /**
     * A bearer token of fixture user [key] (`POST /api/auth/token`), made once per test JVM and shared by
     * the live tests that only need to be signed in. The server allows 10 password logins per IP at once,
     * then one per 6 s (`AuthRateLimits`), and the suite would otherwise go over that. Tests that check a
     * login itself, or sign out / revoke, make their own.
     */
    suspend fun token(key: String): String = tokenLock.withLock {
        tokens[key] ?: HttpClient(OkHttp).use { http ->
            val (username, password) = user(key)
            val r = http.post("$baseUrl/api/auth/token") {
                contentType(ContentType.Application.Json)
                setBody("{\"username\":${Json.encodeToString(username)},\"password\":${Json.encodeToString(password)}}")
            }
            val text = r.bodyAsText()
            check(r.status.value == 201) { "token for $key: ${r.status.value} $text" }
            Json.parseToJsonElement(text).jsonObject.getValue("token").jsonPrimitive.content
        }.also { tokens[key] = it }
    }

    private fun property(name: String): String =
        System.getProperty("togethertunes.testserver.$name")
            ?: error("togethertunes.testserver.$name isn't set: run these tests with ./gradlew :shared:desktopIntegrationTest")
}

package io.siggi.togethertunes.shared.testserver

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

    private fun property(name: String): String =
        System.getProperty("togethertunes.testserver.$name")
            ?: error("togethertunes.testserver.$name isn't set: run these tests with ./gradlew :shared:desktopIntegrationTest")
}

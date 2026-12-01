package io.siggi.togethertunes.shared.servers

import io.siggi.togethertunes.shared.api.appHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.encodedPath
import io.ktor.http.takeFrom
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.ServerInfo
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException

/** A server that answered `GET /api/server-info` as a compatible TogetherTunes server. */
data class CheckedServer(
    /** The server's `publicBaseUrl`, normalised ([ServerAddress.normalizeBaseUrl]); used from here on. */
    val baseUrl: String,
    val info: ServerInfo,
    /** The room of a room link the user typed, to open once signed in; `null` otherwise. */
    val roomRef: String?,
)

/**
 * "Add server": reads what the user typed ([ServerAddress]), asks each candidate base URL for
 * `GET /api/server-info` until one is a TogetherTunes server, checks its `apiVersion`, and switches to
 * the server's `publicBaseUrl` (asking it once more there, so the address the app keeps is known to
 * work and to be the same server software).
 *
 * - Without a scheme `https` is tried first; `http` only when nothing answered over `https` at all
 *   (e.g. `localhost:8080`), never after an `https` server answered.
 * - A redirect to another `/api/server-info` is followed (at most [MAX_REDIRECTS]; e.g. a plain-HTTP
 *   address that sends everything to `https`). No token is involved, so that's safe here, unlike in
 *   [io.siggi.togethertunes.shared.api.ApiClient].
 * - Failures are [ServerCheckException]s: [InvalidServerAddressException], [ServerUnreachableException],
 *   [NotATogetherTunesServerException], [IncompatibleServerException],
 *   [PublicAddressUnreachableException].
 *
 * [engine]: tests pass Ktor's `MockEngine`; without one the platform's engine is used.
 */
class ServerChecker(engine: HttpClientEngine? = null) : AutoCloseable {
    private val http: HttpClient = appHttpClient(engine) {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }

    /** Checks what the user typed; see the class comment. */
    @Throws(ServerCheckException::class, CancellationException::class)
    suspend fun check(input: String): CheckedServer {
        val address = ServerAddress.parse(input)
        var failure: ServerCheckException = ServerUnreachableException()
        for (scheme in address.schemes) {
            var answered = false
            for (base in address.candidates(scheme)) {
                // (No `continue` inside the catch blocks: Kotlin/Native miscompiled that, a wrong cast.)
                var found: Pair<String, ServerInfo>? = null
                try {
                    found = probe(base)
                } catch (e: ServerUnreachableException) {
                    if (!answered) failure = e
                } catch (e: NotATogetherTunesServerException) {
                    answered = true
                    failure = e
                }
                if (found != null) return confirm(found, address.roomRef)
            }
            if (answered) break
        }
        throw failure
    }

    /**
     * Checks the server's own `publicBaseUrl` (when it differs from where it was found) and builds the
     * result. [found]: the base URL that answered and its answer.
     */
    private suspend fun confirm(found: Pair<String, ServerInfo>, roomRef: String?): CheckedServer {
        val (reached, info) = found
        val public = ServerAddress.normalizeBaseUrl(info.publicBaseUrl) ?: throw NotATogetherTunesServerException()
        if (public == reached) return CheckedServer(public, info, roomRef)
        val (publicReached, publicInfo) = try {
            probe(public)
        } catch (_: ServerUnreachableException) {
            throw PublicAddressUnreachableException(public)
        }
        // The public address must name itself (after its own redirects), or the app would keep an
        // address that doesn't lead back to this server.
        val confirmed = ServerAddress.normalizeBaseUrl(publicInfo.publicBaseUrl)
        if (confirmed != public || publicReached != public) throw PublicAddressUnreachableException(public)
        return CheckedServer(public, publicInfo, roomRef)
    }

    /**
     * `GET {base}/api/server-info`, following redirects to another `/api/server-info`. Returns the base
     * URL that answered (normalised) and the checked answer.
     */
    private suspend fun probe(base: String): Pair<String, ServerInfo> {
        var current = base
        repeat(MAX_REDIRECTS + 1) {
            val url = current + SERVER_INFO_PATH
            val (status, location, text) = try {
                val response = http.get(url) { header(HttpHeaders.Accept, "application/json") }
                Triple(response.status, response.headers[HttpHeaders.Location], response.bodyAsText())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                throw ServerUnreachableException(e)
            }
            if (status.value in 300..399 && location != null) {
                current = redirectBase(url, location) ?: throw NotATogetherTunesServerException()
                return@repeat
            }
            if (status != HttpStatusCode.OK) throw NotATogetherTunesServerException()
            val info = try {
                ApiJson.decodeFromString(ServerInfo.serializer(), text)
            } catch (_: SerializationException) {
                throw NotATogetherTunesServerException()
            } catch (_: IllegalArgumentException) {
                throw NotATogetherTunesServerException()
            }
            if (info.name != ServerInfo.SERVER_NAME || info.apiVersion <= 0) throw NotATogetherTunesServerException()
            if (info.apiVersion > MAX_API_VERSION) throw IncompatibleServerException(info.apiVersion, serverIsNewer = true)
            if (info.apiVersion < MIN_API_VERSION) throw IncompatibleServerException(info.apiVersion, serverIsNewer = false)
            return ServerAddress.normalizeBaseUrl(current)!! to info
        }
        throw NotATogetherTunesServerException()
    }

    /** The base URL a redirect from [from] to [location] leads to, when it leads to another server-info. */
    private fun redirectBase(from: String, location: String): String? {
        val target = try {
            URLBuilder(from).takeFrom(location).build()
        } catch (_: Exception) {
            return null
        }
        val path = target.encodedPath
        if (!path.endsWith(SERVER_INFO_PATH)) return null
        val withoutQuery = URLBuilder(target).apply {
            encodedParameters.clear()
            fragment = ""
            encodedPath = path.removeSuffix(SERVER_INFO_PATH)
        }.buildString()
        return ServerAddress.normalizeBaseUrl(withoutQuery)
    }

    override fun close() = http.close()

    companion object {
        const val SERVER_INFO_PATH = "/api/server-info"

        /** The `apiVersion`s this app can talk to. */
        const val MIN_API_VERSION = 1
        const val MAX_API_VERSION = 1

        const val MAX_REDIRECTS = 3
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val REQUEST_TIMEOUT_MS = 20_000L
    }
}

/**
 * Why "Add server" failed. [message] is the app's own text for people; [code] tells the cases apart.
 */
sealed class ServerCheckException(val code: String, message: String, cause: Throwable? = null) : Exception(message, cause) {
    override val message: String get() = super.message ?: ""
}

/** Nothing answered at the address (no connection, TLS failure, timeout). */
class ServerUnreachableException(cause: Throwable? = null) : ServerCheckException(CODE, MESSAGE, cause) {
    companion object {
        const val CODE = "unreachable"
        const val MESSAGE = "Could not reach the server"
    }
}

/** Something answered, but not as a TogetherTunes server. */
class NotATogetherTunesServerException : ServerCheckException(CODE, MESSAGE) {
    companion object {
        const val CODE = "not_togethertunes"
        const val MESSAGE = "This isn't a TogetherTunes server"
    }
}

/** A TogetherTunes server whose `apiVersion` this app can't talk to. */
class IncompatibleServerException(
    val apiVersion: Int,
    /** `true`: the app needs an update; `false`: the server does. */
    val serverIsNewer: Boolean,
) : ServerCheckException(CODE, if (serverIsNewer) MESSAGE_UPDATE_APP else MESSAGE_UPDATE_SERVER) {
    companion object {
        const val CODE = "incompatible"
        const val MESSAGE_UPDATE_APP = "This server needs a newer version of the app"
        const val MESSAGE_UPDATE_SERVER = "This server is too old for this app"
    }
}

/** The server answered, but its own address (`publicBaseUrl`) can't be reached from this device. */
class PublicAddressUnreachableException(val publicBaseUrl: String) :
    ServerCheckException(CODE, "The server's address ($publicBaseUrl) can't be reached from this device") {
    companion object {
        const val CODE = "public_address_unreachable"
    }
}

package io.siggi.togethertunes.shared.auth

import io.siggi.togethertunes.shared.api.appHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.OAuthError
import io.siggi.togethertunes.shared.api.model.OAuthErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * The app login's shared part: authorization code with PKCE in the system browser
 * (`../plan/docs/apps.md#logging-in`, `auth.md#app-login`). The platform launchers (A1, next step) open
 * [AppLoginRequest.authorizeUrl] and hand back the URL the browser was redirected to.
 *
 * 1. [start] makes a PKCE pair and a `state` and builds the `/authorize` URL.
 * 2. The launcher opens it and catches the redirect to [AppLoginRequest.redirectUri].
 * 3. [finish] (or [AppLoginRequest.parseCallback] and then [exchange]) checks the redirect (`state`,
 *    `error=access_denied`) and exchanges the code at `POST /api/oauth/token`.
 *
 * **A code works once**, and using it a second time revokes the token the first exchange gave, so the
 * exchange is sent **at most once per request**, never retried: not after a success, and not after a
 * network error once the request may have been sent (the user starts again with a new [start]). A
 * second [exchange] on the same request throws [AppLoginAlreadyUsedException] without sending anything.
 *
 * Nothing here logs; tokens, codes and verifiers never appear in a `toString` (CLAUDE.md "Secrets").
 *
 * [engine]: tests pass Ktor's `MockEngine`; without one the platform's engine is used.
 */
class AppLogin(engine: HttpClientEngine? = null) : AutoCloseable {
    private val http: HttpClient = oauthHttpClient(engine)

    /**
     * Starts a login on the server at [baseUrl] (its `publicBaseUrl`) with the endpoints from its
     * `server-info` ([appLogin]; an endpoint that is missing or not under [baseUrl] falls back to the
     * server's standard path, so the code and verifier never go to another site).
     *
     * [redirectUri]: [APP_SCHEME_REDIRECT] (mobile) or a [loopbackRedirectUri] (desktop).
     * [deviceName]: what Settings → Sessions shows ("App: …"); trimmed and cut to
     * [DEVICE_NAME_MAX] characters, blank leaves it out (the server's default name is used).
     */
    fun start(baseUrl: String, appLogin: AppLoginInfo, redirectUri: String, deviceName: String?): AppLoginRequest {
        require(isAllowedRedirectUri(redirectUri)) { "Not an app login redirect: $redirectUri" }
        val base = baseUrl.trimEnd('/')
        val pkce = Pkce.generate()
        val state = Pkce.newState()
        val name = cleanDeviceName(deviceName)
        val authorizeEndpoint = endpoint(base, appLogin.authorize, AUTHORIZE_PATH)
        val url = URLBuilder(authorizeEndpoint).apply {
            parameters.append("response_type", "code")
            parameters.append("client_id", CLIENT_ID)
            parameters.append("redirect_uri", redirectUri)
            parameters.append("code_challenge", pkce.challenge)
            parameters.append("code_challenge_method", Pkce.METHOD)
            parameters.append("state", state)
            if (name != null) parameters.append("device_name", name)
        }.buildString()
        return AppLoginRequest(
            authorizeUrl = url,
            redirectUri = redirectUri,
            tokenEndpoint = endpoint(base, appLogin.token, TOKEN_PATH),
            deviceName = name,
            state = state,
            verifier = pkce.verifier,
        )
    }

    /** Checks the redirect [callbackUrl] of [request] and exchanges its code: [AppLoginRequest.parseCallback], then [exchange]. */
    @Throws(AppLoginException::class, CancellationException::class)
    suspend fun finish(request: AppLoginRequest, callbackUrl: String): AppLoginResult =
        exchange(request, request.parseCallback(callbackUrl))

    /**
     * Exchanges [code] (from [AppLoginRequest.parseCallback]) at `POST /api/oauth/token`. Sent at most
     * once per [request]; a second call throws [AppLoginAlreadyUsedException] without sending. Failures:
     * [AppLoginTokenException] (the server's OAuth error, e.g. `invalid_grant` for an expired code),
     * [AppLoginNetworkException], [AppLoginInvalidResponseException].
     */
    @Throws(AppLoginException::class, CancellationException::class)
    suspend fun exchange(request: AppLoginRequest, code: String): AppLoginResult {
        if (code.isEmpty()) throw AppLoginCallbackException(MISSING_CODE)
        request.claimExchange()
        val form = Parameters.build {
            append("grant_type", GRANT_AUTHORIZATION_CODE)
            append("code", code)
            append("redirect_uri", request.redirectUri)
            append("client_id", CLIENT_ID)
            append("code_verifier", request.verifier)
        }
        val (status, text) = http.postOAuthForm(request.tokenEndpoint, form)
        if (!status.isSuccess()) throw oauthError(status.value, text)
        return parseTokenResponse(text)
    }

    override fun close() = http.close()

    /** `POST /api/oauth/token`'s success body. */
    @Serializable
    internal class TokenResponse(
        @SerialName("access_token") val accessToken: String = "",
        @SerialName("token_type") val tokenType: String = "",
        @SerialName("expires_in") val expiresIn: Long = 0,
        val user: Me = Me(),
    )

    companion object {
        /** The apps' OAuth client id. */
        const val CLIENT_ID = "togethertunes-app"

        /** The mobile apps' redirect (custom scheme `togethertunes`, registered by each app). */
        const val APP_SCHEME_REDIRECT = "togethertunes://auth/callback"

        /** The longest device name the server accepts. */
        const val DEVICE_NAME_MAX = 64

        const val AUTHORIZE_PATH = "/authorize"
        const val TOKEN_PATH = "/api/oauth/token"
        const val GRANT_AUTHORIZATION_CODE = "authorization_code"

        private const val LOOPBACK_PATH = "/callback"
        internal const val CONNECT_TIMEOUT_MS = 15_000L
        internal const val REQUEST_TIMEOUT_MS = 30_000L

        internal const val MISSING_CODE = "The browser didn't send back a sign-in code. Please try again."
        internal const val TOKEN_FAILED = "Signing in failed. Please try again."

        /**
         * The desktop redirect for a one-shot listener on [port] of the loopback interface:
         * `http://127.0.0.1:{port}/callback`, or `http://[::1]:{port}/callback` with [ipv6]
         * (never `localhost`, RFC 8252 §8.3).
         */
        fun loopbackRedirectUri(port: Int, ipv6: Boolean = false): String {
            require(port in 1..65535) { "Bad port $port" }
            return "http://${if (ipv6) "[::1]" else "127.0.0.1"}:$port$LOOPBACK_PATH"
        }

        /** Whether [uri] is one of the redirects the server allows ([APP_SCHEME_REDIRECT] or a [loopbackRedirectUri]). */
        fun isAllowedRedirectUri(uri: String): Boolean {
            if (uri == APP_SCHEME_REDIRECT) return true
            val rest = when {
                uri.startsWith("http://127.0.0.1:") -> uri.removePrefix("http://127.0.0.1:")
                uri.startsWith("http://[::1]:") -> uri.removePrefix("http://[::1]:")
                else -> return false
            }
            if (!rest.endsWith(LOOPBACK_PATH)) return false
            val port = rest.removeSuffix(LOOPBACK_PATH)
            return port.isNotEmpty() && port.length <= 5 && port[0] != '0' && port.all { it in '0'..'9' } && port.toInt() in 1..65535
        }

        /** [name] trimmed and cut to [DEVICE_NAME_MAX] characters (not inside a surrogate pair); `null` when blank. */
        fun cleanDeviceName(name: String?): String? {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            var count = 0
            var end = 0
            while (end < trimmed.length && count < DEVICE_NAME_MAX) {
                end += if (trimmed[end].isHighSurrogate() && end + 1 < trimmed.length && trimmed[end + 1].isLowSurrogate()) 2 else 1
                count++
            }
            return trimmed.substring(0, end).trimEnd()
        }

        /** [given] when it is [base] itself or under it, else [base] + [defaultPath]. */
        internal fun endpoint(base: String, given: String, defaultPath: String): String {
            val ok = given.isNotEmpty() && (given == base || given.startsWith("$base/")) &&
                given.none { it == '?' || it == '#' }
            return if (ok) given else base + defaultPath
        }
    }
}

/** An HTTP client for the OAuth endpoints: no redirects (codes go only to the server's own endpoint), short timeouts. */
internal fun oauthHttpClient(engine: HttpClientEngine?): HttpClient =
    appHttpClient(engine) {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = AppLogin.CONNECT_TIMEOUT_MS
            requestTimeoutMillis = AppLogin.REQUEST_TIMEOUT_MS
        }
    }

/** POSTs [form] to [url] with `Accept: application/json`; any failure to get an answer is [AppLoginNetworkException]. */
@Throws(AppLoginNetworkException::class, CancellationException::class)
internal suspend fun HttpClient.postOAuthForm(url: String, form: Parameters): Pair<HttpStatusCode, String> = try {
    val response = post(url) {
        header(HttpHeaders.Accept, ContentType.Application.Json.toString())
        setBody(FormDataContent(form))
    }
    response.status to response.bodyAsText()
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    throw AppLoginNetworkException(e)
}

/** The OAuth error body `{error, error_description}` in [text], or `null` when it isn't one. */
internal fun parseOAuthError(text: String): OAuthError? = try {
    ApiJson.decodeFromString(OAuthError.serializer(), text).takeIf { it.error.isNotEmpty() }
} catch (_: SerializationException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

/** An OAuth endpoint's error answer as [AppLoginTokenException] (a non-OAuth body gives `http_<status>`). */
internal fun oauthError(status: Int, text: String): AppLoginTokenException {
    val error = parseOAuthError(text)
    return AppLoginTokenException(
        status = status,
        error = error?.error ?: "http_$status",
        description = error?.errorDescription?.takeIf { it.isNotBlank() } ?: AppLogin.TOKEN_FAILED,
    )
}

/** The token endpoint's success body as a result; anything that isn't a Bearer token for a user is [AppLoginInvalidResponseException]. */
@Throws(AppLoginInvalidResponseException::class)
internal fun parseTokenResponse(text: String): AppLoginResult {
    val body = try {
        ApiJson.decodeFromString(AppLogin.TokenResponse.serializer(), text)
    } catch (e: SerializationException) {
        throw AppLoginInvalidResponseException(e)
    } catch (e: IllegalArgumentException) {
        throw AppLoginInvalidResponseException(e)
    }
    if (body.accessToken.isEmpty() || !body.tokenType.equals("Bearer", ignoreCase = true) || body.user.id.isEmpty()) {
        throw AppLoginInvalidResponseException(null)
    }
    return AppLoginResult(body.accessToken, body.expiresIn, body.user)
}

/**
 * One started app login ([AppLogin.start]): what the launcher opens, the redirect it waits for, and
 * the secrets that must match. Use it for one browser round trip; after a failure start again.
 */
@OptIn(ExperimentalAtomicApi::class)
class AppLoginRequest internal constructor(
    /** The `/authorize` URL to open in the system browser. */
    val authorizeUrl: String,
    /** The `redirect_uri` the browser comes back to. */
    val redirectUri: String,
    /** `POST /api/oauth/token`. */
    val tokenEndpoint: String,
    /** The device name sent, after cleaning; `null` when none was. */
    val deviceName: String?,
    /** The random `state`; the redirect must bring it back. */
    val state: String,
    internal val verifier: String,
) {
    private val exchanged = AtomicBoolean(false)

    /** Whether the code exchange was sent already (it never is twice). */
    @OptIn(ExperimentalAtomicApi::class)
    val isExchanged: Boolean get() = exchanged.load()

    internal fun claimExchange() {
        if (!exchanged.compareAndSet(false, true)) throw AppLoginAlreadyUsedException()
    }

    /**
     * Checks the URL the browser was redirected to and returns its code:
     * - it must be [redirectUri] (scheme, host, port and path) with each parameter at most once;
     * - `state` must match, also for an error (else [AppLoginStateMismatchException]; such a redirect
     *   wasn't started by this request and is ignored);
     * - `error=access_denied` (the user chose Deny) → [AppLoginDeniedException]; another `error` →
     *   [AppLoginCallbackException] with it;
     * - otherwise a non-empty `code`.
     */
    @Throws(AppLoginException::class)
    fun parseCallback(callbackUrl: String): String {
        val url = try {
            Url(callbackUrl)
        } catch (e: Exception) {
            throw AppLoginCallbackException(BAD_REDIRECT, cause = e)
        }
        val expected = Url(redirectUri)
        if (!url.protocol.name.equals(expected.protocol.name, ignoreCase = true) ||
            !url.host.equals(expected.host, ignoreCase = true) ||
            url.port != expected.port ||
            url.encodedPath != expected.encodedPath
        ) {
            throw AppLoginCallbackException(BAD_REDIRECT)
        }
        val params = url.parameters
        for (name in params.names()) {
            if (params.getAll(name).orEmpty().size > 1) throw AppLoginCallbackException(BAD_REDIRECT)
        }
        val returnedState = params["state"]
        if (returnedState == null || !constantTimeEquals(returnedState, state)) throw AppLoginStateMismatchException()
        val error = params["error"]
        if (error != null) {
            if (error == OAuthErrorCode.ACCESS_DENIED) throw AppLoginDeniedException()
            throw AppLoginCallbackException(params["error_description"]?.takeIf { it.isNotBlank() } ?: AppLogin.TOKEN_FAILED, error)
        }
        val code = params["code"]
        if (code.isNullOrEmpty()) throw AppLoginCallbackException(AppLogin.MISSING_CODE)
        return code
    }

    override fun toString(): String = "AppLoginRequest(redirectUri=$redirectUri, deviceName=$deviceName)"

    private companion object {
        const val BAD_REDIRECT = "The browser came back with an unexpected address. Please try again."

        fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
            return diff == 0
        }
    }
}

/** A finished app login: the bearer token (for the token store), its idle lifetime and the user (`GET /api/me`). */
class AppLoginResult(
    val accessToken: String,
    /** Seconds until the token expires if unused (sliding). */
    val expiresInSeconds: Long,
    val user: Me,
) {
    override fun toString(): String = "AppLoginResult(expiresInSeconds=$expiresInSeconds, user=${user.id})"
}

/**
 * A failed app login. [code]: an OAuth error (`access_denied`, `invalid_grant`, …) or the app's own
 * (`state_mismatch`, `bad_redirect`, `already_used`, `network_error`, `invalid_response`). [message] is
 * for people: the server's `error_description` where there is one, else the app's own text.
 */
sealed class AppLoginException(val code: String, message: String, cause: Throwable? = null) : Exception(message, cause) {
    override val message: String get() = super.message ?: ""
}

/** The user chose Deny on the consent page (`error=access_denied`). */
class AppLoginDeniedException : AppLoginException(OAuthErrorCode.ACCESS_DENIED, "Signing in was denied.")

/** The redirect's `state` doesn't match: not this login's answer. */
class AppLoginStateMismatchException :
    AppLoginException("state_mismatch", "The browser's answer doesn't belong to this sign-in. Please try again.")

/** The redirect isn't usable: another address, repeated parameters, no code, or an error other than Deny. */
class AppLoginCallbackException(message: String, code: String = "bad_redirect", cause: Throwable? = null) :
    AppLoginException(code, message, cause)

/** The token endpoint refused the code: its OAuth [error] (e.g. `invalid_grant`) and HTTP [status]. */
class AppLoginTokenException(val status: Int, val error: String, description: String) :
    AppLoginException(error, description)

/** The exchange was already sent for this request; codes work once, so start again. */
class AppLoginAlreadyUsedException :
    AppLoginException("already_used", "This sign-in was already used. Please sign in again.")

/** The server couldn't be reached, or the connection broke, during the exchange. Not retried: start again. */
class AppLoginNetworkException(cause: Throwable?) :
    AppLoginException("network_error", "The server couldn't be reached. Please sign in again.", cause)

/** The token endpoint answered with something that isn't a token response. */
class AppLoginInvalidResponseException(cause: Throwable?) :
    AppLoginException("invalid_response", "The server's answer couldn't be read. Please sign in again.", cause)

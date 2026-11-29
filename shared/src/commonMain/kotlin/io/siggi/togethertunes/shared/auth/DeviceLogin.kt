package io.siggi.togethertunes.shared.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import io.siggi.togethertunes.shared.api.model.OAuthErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Device code login (RFC 8628; `../plan/docs/apps.md#logging-in`, "Device code"): for devices where the
 * browser is awkward (headsets, TVs) or as the "Sign in with a code" option everywhere.
 *
 * 1. [requestCode]: `POST /api/oauth/device` (`client_id`, `device_name`) at `server-info`'s
 *    `appLogin.deviceAuthorization` → a [DeviceCode] with the user code and the link to show.
 * 2. The user opens the link on a phone or computer where they're signed in, enters the code and
 *    chooses Allow.
 * 3. [awaitToken] polls `POST /api/oauth/token` every interval, waiting one interval before the first
 *    poll too: `authorization_pending` keeps polling, `slow_down` adds 5 s to the interval for the rest
 *    of this login, `access_denied` → [AppLoginDeniedException], `expired_token` (or the code's lifetime
 *    running out here) → [AppLoginExpiredException], `invalid_grant` and other errors →
 *    [AppLoginTokenException] with the server's message.
 *
 * **A device code gives only one token**, so once a poll got it (or a final answer), the code is
 * finished and [poll] / [awaitToken] throw [AppLoginAlreadyUsedException] without sending anything. A poll
 * that fails on the network is harmless to repeat (the server answers `invalid_grant` if a lost answer
 * held the token), so [awaitToken] keeps going, waiting longer each time, until the code expires.
 *
 * Nothing here logs; the device code and the token never appear in a `toString`.
 */
class DeviceLogin(engine: HttpClientEngine? = null) : AutoCloseable {
    private val http: HttpClient = oauthHttpClient(engine)

    /**
     * Asks the server at [baseUrl] (its `publicBaseUrl`) for a code. [appLogin]'s endpoints are used when
     * they are under [baseUrl], else the standard paths (as [AppLogin.start]). [deviceName] is cleaned as
     * [AppLogin.cleanDeviceName]; blank leaves it out.
     */
    @Throws(AppLoginException::class, CancellationException::class)
    suspend fun requestCode(
        baseUrl: String,
        appLogin: AppLoginInfo,
        deviceName: String?,
        timeSource: TimeSource = TimeSource.Monotonic,
    ): DeviceCode {
        val base = baseUrl.trimEnd('/')
        val name = AppLogin.cleanDeviceName(deviceName)
        val form = Parameters.build {
            append("client_id", AppLogin.CLIENT_ID)
            if (name != null) append("device_name", name)
        }
        val endpoint = AppLogin.endpoint(base, appLogin.deviceAuthorization, DEVICE_PATH)
        val (status, text) = http.postOAuthForm(endpoint, form)
        if (!status.isSuccess()) throw oauthError(status.value, text)
        val body = try {
            ApiJson.decodeFromString(DeviceCodeResponse.serializer(), text)
        } catch (e: SerializationException) {
            throw AppLoginInvalidResponseException(e)
        } catch (e: IllegalArgumentException) {
            throw AppLoginInvalidResponseException(e)
        }
        if (body.deviceCode.isEmpty() || body.userCode.isBlank() || !isWebUrl(body.verificationUri) || body.expiresIn <= 0) {
            throw AppLoginInvalidResponseException(null)
        }
        val complete = body.verificationUriComplete?.takeIf { isWebUrl(it) } ?: body.verificationUri
        return DeviceCode(
            userCode = body.userCode.trim(),
            verificationUri = body.verificationUri,
            verificationUriComplete = complete,
            expiresIn = body.expiresIn.seconds,
            initialInterval = (body.interval ?: DEFAULT_INTERVAL_S).coerceIn(1, MAX_INTERVAL_S).seconds,
            tokenEndpoint = AppLogin.endpoint(base, appLogin.token, AppLogin.TOKEN_PATH),
            deviceName = name,
            deviceCode = body.deviceCode,
            issuedAt = timeSource.markNow(),
        )
    }

    /**
     * One poll of the token endpoint for [code], now. [DevicePoll.Pending] and [DevicePoll.SlowDown] (which
     * has already added 5 s to [DeviceCode.interval]) mean "ask again later"; a token or a final error
     * finishes the code. Network failures throw [AppLoginNetworkException] and leave the code usable.
     */
    @Throws(AppLoginException::class, CancellationException::class)
    suspend fun poll(code: DeviceCode): DevicePoll {
        code.checkOpen()
        val form = Parameters.build {
            append("grant_type", GRANT_DEVICE_CODE)
            append("device_code", code.deviceCode)
            append("client_id", AppLogin.CLIENT_ID)
        }
        val (status, text) = http.postOAuthForm(code.tokenEndpoint, form)
        if (status.isSuccess()) {
            code.finish()
            return DevicePoll.Token(parseTokenResponse(text))
        }
        val error = parseOAuthError(text)
        when (error?.error) {
            OAuthErrorCode.AUTHORIZATION_PENDING -> return DevicePoll.Pending
            OAuthErrorCode.SLOW_DOWN -> {
                code.slowDown()
                return DevicePoll.SlowDown
            }
        }
        if (status.value >= 500 || status.value == 429) {
            // The server is having trouble; like a network failure, polling again is harmless.
            throw AppLoginNetworkException(null)
        }
        code.finish()
        throw when (error?.error) {
            OAuthErrorCode.ACCESS_DENIED -> AppLoginDeniedException()
            OAuthErrorCode.EXPIRED_TOKEN -> AppLoginExpiredException()
            else -> oauthError(status.value, text)
        }
    }

    /**
     * Polls until the user decides or the code expires, and returns the token. Waits [DeviceCode.interval]
     * before every poll (the first too). After a network failure it waits twice as long each time (at most
     * [MAX_BACKOFF]) and tells [onProgress] `true`; the next answer tells it `false`. Cancelling the
     * coroutine stops polling.
     */
    @Throws(AppLoginException::class, CancellationException::class)
    suspend fun awaitToken(code: DeviceCode, onProgress: (connectionProblem: Boolean) -> Unit = {}): AppLoginResult {
        code.checkOpen()
        var failures = 0
        while (true) {
            var wait = code.interval
            if (failures > 0) {
                repeat(failures.coerceAtMost(6)) { wait *= 2 }
                wait = minOf(wait, maxOf(MAX_BACKOFF, code.interval))
            }
            if (code.issuedAt.elapsedNow() + wait >= code.expiresIn) {
                // The code expires before the next poll would be answered.
                delay(maxOf(Duration.ZERO, code.expiresIn - code.issuedAt.elapsedNow()))
                code.finish()
                throw AppLoginExpiredException()
            }
            delay(wait)
            val answer = try {
                poll(code)
            } catch (e: AppLoginNetworkException) {
                failures++
                onProgress(true)
                continue
            }
            if (failures > 0) {
                failures = 0
                onProgress(false)
            }
            if (answer is DevicePoll.Token) return answer.result
        }
    }

    override fun close() = http.close()

    @Serializable
    internal class DeviceCodeResponse(
        @SerialName("device_code") val deviceCode: String = "",
        @SerialName("user_code") val userCode: String = "",
        @SerialName("verification_uri") val verificationUri: String = "",
        @SerialName("verification_uri_complete") val verificationUriComplete: String? = null,
        @SerialName("expires_in") val expiresIn: Long = 0,
        val interval: Long? = null,
    )

    companion object {
        const val DEVICE_PATH = "/api/oauth/device"
        const val GRANT_DEVICE_CODE = "urn:ietf:params:oauth:grant-type:device_code"

        /** RFC 8628 §3.2: the interval when the server sends none. */
        const val DEFAULT_INTERVAL_S = 5L
        private const val MAX_INTERVAL_S = 60L

        /** What `slow_down` adds to the interval (RFC 8628 §3.5). */
        val SLOW_DOWN_STEP: Duration = 5.seconds

        /** The longest wait between polls after network failures. */
        val MAX_BACKOFF: Duration = 60.seconds

        private fun isWebUrl(s: String): Boolean {
            if (!(s.startsWith("https://") || s.startsWith("http://"))) return false
            return try {
                Url(s).host.isNotEmpty()
            } catch (_: Exception) {
                false
            }
        }
    }
}

/** The answer of one [DeviceLogin.poll]. */
sealed class DevicePoll {
    /** The user hasn't decided yet (`authorization_pending`). */
    data object Pending : DevicePoll()

    /** Polled too soon (`slow_down`); [DeviceCode.interval] is now 5 s longer. */
    data object SlowDown : DevicePoll()

    /** Allowed: the token. The code is finished. */
    class Token(val result: AppLoginResult) : DevicePoll() {
        override fun toString(): String = "Token($result)"
    }
}

/** A code from [DeviceLogin.requestCode]: what to show the user, and the secret device code to poll with. */
@OptIn(ExperimentalAtomicApi::class)
class DeviceCode internal constructor(
    /** The code the user enters (`BCDF-GHJK`). */
    val userCode: String,
    /** Where the user enters it (`https://tunes.example/link`). */
    val verificationUri: String,
    /** The link with the code filled in, for the QR code ([verificationUri] if the server sent none). */
    val verificationUriComplete: String,
    /** How long the code lasts from when it was issued. */
    val expiresIn: Duration,
    /** The server's polling interval. */
    val initialInterval: Duration,
    internal val tokenEndpoint: String,
    /** The device name sent, after cleaning; `null` when none was. */
    val deviceName: String?,
    internal val deviceCode: String,
    internal val issuedAt: TimeMark,
) {
    private val finished = AtomicBoolean(false)
    private val slowDowns = AtomicInt(0)

    /** The interval polls wait now: [initialInterval] plus 5 s for every `slow_down`. */
    val interval: Duration get() = initialInterval + DeviceLogin.SLOW_DOWN_STEP * slowDowns.load()

    /** Whether the code got its token or a final answer (it is never polled again). */
    val isFinished: Boolean get() = finished.load()

    /** Time left before the code expires (zero when it has). */
    val remaining: Duration get() = maxOf(Duration.ZERO, expiresIn - issuedAt.elapsedNow())

    internal fun slowDown() {
        slowDowns.fetchAndAdd(1)
    }

    internal fun finish() = finished.store(true)

    internal fun checkOpen() {
        if (finished.load()) throw AppLoginAlreadyUsedException()
    }

    override fun toString(): String = "DeviceCode(userCode=$userCode, verificationUri=$verificationUri, deviceName=$deviceName)"
}

/** The code expired before the user allowed it (`expired_token`); a new code can be requested. */
class AppLoginExpiredException :
    AppLoginException(OAuthErrorCode.EXPIRED_TOKEN, "The code has expired. Get a new code to try again.")

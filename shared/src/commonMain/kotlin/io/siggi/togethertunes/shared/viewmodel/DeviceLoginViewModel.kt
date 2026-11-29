package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import io.siggi.togethertunes.shared.auth.AppLoginDeniedException
import io.siggi.togethertunes.shared.auth.AppLoginException
import io.siggi.togethertunes.shared.auth.AppLoginExpiredException
import io.siggi.togethertunes.shared.auth.AppLoginNetworkException
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.DeviceCode
import io.siggi.togethertunes.shared.auth.DeviceLogin
import io.siggi.togethertunes.shared.qr.QrCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * The "Sign in with a code" screen (device code login, [DeviceLogin]): asks the server for a code, shows
 * it with the link and a QR code of the link with the code filled in, and polls until the user allows it
 * on their phone or computer.
 *
 * [start] gets a code (also to start again after it expired), [cancel] stops polling (leaving the
 * screen). [onSignedIn] gets the token once; storing it is the caller's (token store, server list).
 * Each platform draws [state]; the texts here are the screen's wording.
 */
class DeviceLoginViewModel(
    private val baseUrl: String,
    private val appLogin: AppLoginInfo,
    private val deviceName: String?,
    private val scope: CoroutineScope,
    private val login: DeviceLogin = DeviceLogin(),
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val onSignedIn: suspend (AppLoginResult) -> Unit = {},
) {
    private var ownsScope = false

    /**
     * For Swift: runs on its own main-thread scope ([MainScope]), which [close] ends. [onSignedIn] is
     * called on the main thread.
     */
    constructor(
        baseUrl: String,
        appLogin: AppLoginInfo,
        deviceName: String?,
        onSignedIn: (AppLoginResult) -> Unit,
    ) : this(baseUrl, appLogin, deviceName, MainScope(), onSignedIn = { onSignedIn(it) }) {
        ownsScope = true
    }

    private val _state = MutableStateFlow<DeviceLoginState>(DeviceLoginState.Idle)
    val state: StateFlow<DeviceLoginState> = _state.asStateFlow()

    private var job: Job? = null

    /** Gets a new code and waits for the user; a running attempt is dropped first. Does nothing once signed in. */
    fun start() {
        if (_state.value is DeviceLoginState.SignedIn) return
        job?.cancel()
        _state.value = DeviceLoginState.RequestingCode
        job = scope.launch {
            val code = try {
                login.requestCode(baseUrl, appLogin, deviceName, timeSource)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppLoginException) {
                // Getting a code changes nothing on the server, so trying again is always fine.
                _state.value = DeviceLoginState.Failed(e.code, e.message, startAgainLabel = TRY_AGAIN)
                return@launch
            }
            _state.value = showing(code, connectionProblem = false)
            val result = try {
                login.awaitToken(code) { problem ->
                    _state.update { s -> if (s is DeviceLoginState.ShowingCode) s.copy(connectionProblem = problem) else s }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppLoginExpiredException) {
                _state.value = DeviceLoginState.Failed(e.code, EXPIRED, startAgainLabel = GET_NEW_CODE)
                return@launch
            } catch (e: AppLoginDeniedException) {
                _state.value = DeviceLoginState.Failed(e.code, DENIED, startAgainLabel = null)
                return@launch
            } catch (e: AppLoginNetworkException) {
                _state.value = DeviceLoginState.Failed(e.code, e.message, startAgainLabel = TRY_AGAIN)
                return@launch
            } catch (e: AppLoginException) {
                // invalid_grant and the like: stop and show the server's message.
                _state.value = DeviceLoginState.Failed(e.code, e.message, startAgainLabel = null)
                return@launch
            }
            _state.value = DeviceLoginState.SignedIn(result)
            onSignedIn(result)
        }
    }

    /** Stops getting a code or polling (the screen is closed); a later [start] begins again. */
    fun cancel() {
        job?.cancel()
        job = null
        if (_state.value !is DeviceLoginState.SignedIn) _state.value = DeviceLoginState.Idle
    }

    /** Stops everything; with the Swift constructor also ends its scope and the HTTP client. */
    fun close() {
        cancel()
        if (ownsScope) scope.cancel()
        login.close()
    }

    private fun showing(code: DeviceCode, connectionProblem: Boolean) = DeviceLoginState.ShowingCode(
        userCode = code.userCode,
        link = code.verificationUri,
        linkText = displayLink(code.verificationUri),
        qrLink = code.verificationUriComplete,
        qr = QrCode.encode(code.verificationUriComplete, QrCode.Ecc.M),
        connectionProblem = connectionProblem,
    )

    companion object {
        const val TITLE = "Sign in with a code"
        const val OPEN_LINK = "On your phone or computer, open"
        const val ENTER_CODE = "and enter this code:"
        const val HINT = "Sign in there if you need to, check that the code matches, and choose Allow."
        const val SCAN = "Or scan the QR code."
        const val QR_DESCRIPTION = "QR code of the sign-in link"
        const val WAITING = "Waiting for you to allow it…"
        const val REQUESTING = "Getting a code…"
        const val CONNECTION_PROBLEM = "Can't reach the server. Still trying…"
        const val EXPIRED = "The code has expired."
        const val DENIED = "Signing in was denied."
        const val GET_NEW_CODE = "Get a new code"
        const val TRY_AGAIN = "Try again"
        const val CANCEL = "Cancel"

        /** [url] as people read it: without `https://` and a trailing `/` (`tunes.example/link`). */
        fun displayLink(url: String): String = url.removePrefix("https://").trimEnd('/')
    }
}

/** What the "Sign in with a code" screen shows. */
sealed class DeviceLoginState {
    /** Not started (or cancelled). */
    data object Idle : DeviceLoginState()

    /** Asking the server for a code. */
    data object RequestingCode : DeviceLoginState()

    /**
     * The code to enter: [userCode] large, [linkText] (the link to open, [link]) and [qr] (a QR code of
     * [qrLink], the link with the code filled in; `null` only if it can't be encoded). [connectionProblem]
     * while polls fail on the network (polling goes on).
     */
    data class ShowingCode(
        val userCode: String,
        val link: String,
        val linkText: String,
        val qrLink: String,
        val qr: QrCode?,
        val connectionProblem: Boolean,
    ) : DeviceLoginState()

    /** Allowed: the token is in [result] (given to `onSignedIn`). */
    class SignedIn(val result: AppLoginResult) : DeviceLoginState() {
        override fun toString(): String = "SignedIn($result)"
    }

    /**
     * Stopped. [code]: `expired_token`, `access_denied`, `invalid_grant`, `network_error`, …; [message] for
     * people. [startAgainLabel]: the button that calls [DeviceLoginViewModel.start] again, or `null` when
     * the screen only offers going back (Deny, an invalid code).
     */
    data class Failed(val code: String, val message: String, val startAgainLabel: String?) : DeviceLoginState()
}

/** How to sign in: in the browser on this device, or with a code entered on another device. */
enum class SignInMethod { BROWSER, CODE }

/**
 * The sign-in screen's two buttons. Devices where typing a password is awkward (headsets, TVs:
 * [leadWithCode]) lead with "Sign in with a code" and keep the browser as the smaller option; everywhere
 * else the browser leads and the code is the smaller option.
 */
class SignInChoices(val leadWithCode: Boolean) {
    /** The big button. */
    val primary: SignInMethod get() = if (leadWithCode) SignInMethod.CODE else SignInMethod.BROWSER

    /** The smaller option under it. */
    val secondary: SignInMethod get() = if (leadWithCode) SignInMethod.BROWSER else SignInMethod.CODE

    val primaryLabel: String get() = label(primary)
    val secondaryLabel: String get() = label(secondary)

    fun label(method: SignInMethod): String = when (method) {
        SignInMethod.CODE -> SIGN_IN_WITH_CODE
        SignInMethod.BROWSER -> if (leadWithCode) SIGN_IN_WITH_BROWSER_HERE else SIGN_IN
    }

    companion object {
        const val SIGN_IN = "Sign in"
        const val SIGN_IN_WITH_CODE = "Sign in with a code"
        const val SIGN_IN_WITH_BROWSER_HERE = "Sign in with the browser on this device"
    }
}

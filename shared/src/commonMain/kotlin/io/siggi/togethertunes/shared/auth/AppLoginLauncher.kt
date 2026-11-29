package io.siggi.togethertunes.shared.auth

import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import kotlinx.coroutines.CancellationException

/**
 * Opens the app login in the **system browser** and waits for its redirect (`auth.md#app-login`): one
 * implementation per platform where the Kotlin side drives it (Custom Tabs on Android, a loopback listener
 * plus the default browser on the desktop). The Apple apps use `ASWebAuthenticationSession` from Swift and
 * call [AppLogin.start] / [AppLogin.finish] themselves.
 *
 * Never an in-app web view (CLAUDE.md).
 */
interface AppLoginLauncher {
    /**
     * One browser round trip: prepares the redirect, calls [start] with its `redirect_uri` (it builds the
     * [AppLoginRequest] with [AppLogin.start]), opens the request's [AppLoginRequest.authorizeUrl] and
     * returns the URL the browser came back to (unchecked; [AppLogin.finish] checks it).
     *
     * Throws [AppLoginCancelledException] when the user closes the browser without finishing,
     * [AppLoginTimeoutException] when no answer comes in time, and [AppLoginBrowserException] when no
     * browser could be opened. Cancelling the coroutine stops waiting and frees the redirect.
     */
    @Throws(AppLoginException::class, CancellationException::class)
    suspend fun authorize(start: (redirectUri: String) -> AppLoginRequest): String
}

/**
 * The whole app login with [launcher]: [AppLogin.start], the browser, then [AppLogin.finish] (the code
 * exchange, sent at most once). Storing the token is up to the caller.
 */
@Throws(AppLoginException::class, CancellationException::class)
suspend fun AppLogin.signIn(
    launcher: AppLoginLauncher,
    baseUrl: String,
    appLogin: AppLoginInfo,
    deviceName: String?,
): AppLoginResult {
    var request: AppLoginRequest? = null
    val callbackUrl = launcher.authorize { redirectUri ->
        check(request == null) { "authorize called start twice" } // not-ui
        start(baseUrl, appLogin, redirectUri, deviceName).also { request = it }
    }
    val started = checkNotNull(request) { "authorize returned without calling start" } // not-ui
    return finish(started, callbackUrl)
}

/** The user closed the browser (or the sign-in sheet) without finishing. Nothing was sent; start again. */
class AppLoginCancelledException : AppLoginException("cancelled", "Signing in was cancelled.")

/** The browser didn't come back in time. Start again. */
class AppLoginTimeoutException : AppLoginException("timeout", "Signing in took too long. Please try again.")

/** No browser could be opened for the sign-in. "Sign in with a code" still works. */
class AppLoginBrowserException(cause: Throwable? = null) :
    AppLoginException("no_browser", "No browser could be opened to sign in. Try signing in with a code instead.", cause)

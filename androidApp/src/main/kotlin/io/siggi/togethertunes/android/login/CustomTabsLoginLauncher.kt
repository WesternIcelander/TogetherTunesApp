package io.siggi.togethertunes.android.login

import android.app.Activity
import android.content.Context
import android.content.Intent
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginException
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.auth.AppLoginRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Android app login: the `/authorize` page in a **Custom Tab** (AndroidX Browser), or in the default
 * browser when no browser supports Custom Tabs; the browser comes back on `togethertunes://auth/callback`.
 *
 * How the pieces fit (the pattern of RFC 8252 §7.1 apps):
 * - [authorize] registers the login in [PendingAppLogin] and starts [LoginBrowserActivity], an invisible
 *   activity that opens the browser and waits on top of the app.
 * - The browser's redirect opens [AuthRedirectActivity] (the intent filter for the callback), which hands
 *   the URL to [LoginBrowserActivity]; that completes the login and closes, so the app is in front again.
 * - Coming back to [LoginBrowserActivity] without a redirect (the user closed the tab or switched back)
 *   is [io.siggi.togethertunes.shared.auth.AppLoginCancelledException].
 *
 * One login at a time: starting another one cancels the earlier one. If Android ends the app's process
 * while the browser is open, the login is lost and the user starts again.
 */
class CustomTabsLoginLauncher(private val context: Context) : AppLoginLauncher {

    @Throws(AppLoginException::class, CancellationException::class)
    override suspend fun authorize(start: (redirectUri: String) -> AppLoginRequest): String {
        val request = start(AppLogin.APP_SCHEME_REDIRECT)
        val result = CompletableDeferred<String>()
        val id = PendingAppLogin.begin(result)
        try {
            withContext(Dispatchers.Main) {
                val intent = Intent(context, LoginBrowserActivity::class.java)
                    .putExtra(LoginBrowserActivity.EXTRA_URL, request.authorizeUrl)
                    .putExtra(LoginBrowserActivity.EXTRA_ID, id)
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
            return result.await()
        } finally {
            PendingAppLogin.end(id)
        }
    }
}

/** The one login waiting for the browser (in memory: a new process has none). */
internal object PendingAppLogin {
    private var current: Pair<Long, CompletableDeferred<String>>? = null
    private var nextId = 1L

    @Synchronized
    fun begin(result: CompletableDeferred<String>): Long {
        current?.second?.completeExceptionally(io.siggi.togethertunes.shared.auth.AppLoginCancelledException())
        val id = nextId++
        current = id to result
        return id
    }

    /** Whether login [id] is still waiting. */
    @Synchronized
    fun isWaiting(id: Long): Boolean = current?.first == id && current?.second?.isCompleted == false

    @Synchronized
    fun complete(id: Long, callbackUrl: String) {
        if (current?.first == id) current?.second?.complete(callbackUrl)
    }

    @Synchronized
    fun fail(id: Long, error: Throwable) {
        if (current?.first == id) current?.second?.completeExceptionally(error)
    }

    @Synchronized
    fun end(id: Long) {
        if (current?.first == id) current = null
    }
}

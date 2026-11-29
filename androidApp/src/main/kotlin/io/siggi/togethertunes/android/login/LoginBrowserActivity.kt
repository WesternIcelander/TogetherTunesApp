package io.siggi.togethertunes.android.login

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginBrowserException
import io.siggi.togethertunes.shared.auth.AppLoginCancelledException

/**
 * Invisible, on top of the app while the sign-in page is open ([CustomTabsLoginLauncher]): opens the browser
 * once, gets the redirect from [AuthRedirectActivity] (`onNewIntent`; it is `singleTask`, so the redirect
 * clears the Custom Tab above it), and closes. Resumed without a redirect means the user came back
 * without finishing: cancelled.
 */
class LoginBrowserActivity : Activity() {
    private var id = 0L
    private var browserOpened = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getLongExtra(EXTRA_ID, 0L)
        browserOpened = savedInstanceState?.getBoolean(STATE_OPENED) ?: false
        // Started by a redirect with no login waiting (a stray link, or after the process was restarted).
        if (intent.data != null) finishWith(intent.data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The redirect: AuthRedirectActivity passes the callback URL as data.
        intent.data?.let { finishWith(it) }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        if (!PendingAppLogin.isWaiting(id)) {
            finish()
            return
        }
        if (!browserOpened) {
            browserOpened = true
            val url = intent.getStringExtra(EXTRA_URL)
            try {
                openBrowser(this, Uri.parse(url ?: ""))
            } catch (e: ActivityNotFoundException) {
                PendingAppLogin.fail(id, AppLoginBrowserException(e))
                finish()
            }
        } else {
            // Back from the browser without a redirect.
            PendingAppLogin.fail(id, AppLoginCancelledException())
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_OPENED, browserOpened)
    }

    private fun finishWith(callback: Uri?) {
        if (callback != null && isCallback(callback)) PendingAppLogin.complete(id, callback.toString())
        finish()
        overridePendingTransitionCompat()
    }

    @Suppress("DEPRECATION")
    private fun overridePendingTransitionCompat() = overridePendingTransition(0, 0)

    companion object {
        internal const val EXTRA_URL = "io.siggi.togethertunes.login.URL" // not-ui
        internal const val EXTRA_ID = "io.siggi.togethertunes.login.ID" // not-ui
        private const val STATE_OPENED = "browserOpened" // not-ui
        private val CALLBACK: Uri = Uri.parse(AppLogin.APP_SCHEME_REDIRECT)

        /** Whether [uri] is the app login redirect (`togethertunes://auth/callback`, any query). */
        internal fun isCallback(uri: Uri): Boolean =
            uri.scheme.equals(CALLBACK.scheme, ignoreCase = true) &&
                uri.host.equals(CALLBACK.host, ignoreCase = true) &&
                uri.path == CALLBACK.path

        /**
         * Opens [uri] in a Custom Tab of a browser that supports them (the default browser first), else in
         * the default browser. Throws [ActivityNotFoundException] when there is no browser at all.
         */
        internal fun openBrowser(context: Context, uri: Uri) {
            val customTabsPackage = CustomTabsClient.getPackageName(context, null)
            if (customTabsPackage != null) {
                val tab = CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                    .setUrlBarHidingEnabled(false)
                    .build()
                tab.intent.setPackage(customTabsPackage)
                tab.launchUrl(context, uri)
            } else {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
            }
        }
    }
}

/**
 * Receives `togethertunes://auth/callback?…` from the browser (exported, with the intent filter) and passes
 * it to [LoginBrowserActivity], which is `singleTask`: the Custom Tab above it closes and it gets the URL.
 * Never shows anything.
 */
class AuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        if (data != null && LoginBrowserActivity.isCallback(data)) {
            startActivity(
                Intent(this, LoginBrowserActivity::class.java)
                    .setData(data)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
        finish()
    }
}

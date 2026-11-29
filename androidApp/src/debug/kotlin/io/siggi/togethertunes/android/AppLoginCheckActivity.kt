package io.siggi.togethertunes.android

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import io.siggi.togethertunes.android.login.CustomTabsLoginLauncher
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginException
import io.siggi.togethertunes.shared.auth.signIn
import io.siggi.togethertunes.shared.servers.ServerChecker
import kotlinx.coroutines.launch

/**
 * Debug builds only: runs the app login (Custom Tabs launcher) against a server and logs the outcome, for an
 * agent driving the emulator. Start it with
 * `adb shell am start -n io.siggi.togethertunes/io.siggi.togethertunes.android.AppLoginCheckActivity --es baseUrl http://127.0.0.1:PORT`
 * (with `adb reverse tcp:PORT tcp:PORT` for a test server on the host) and read `adb logcat -s AppLoginCheck`:
 * `OK user=<username>` or `FAILED <code>`. Nothing secret is logged and the token isn't stored.
 */
class AppLoginCheckActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val baseUrl = intent.getStringExtra("baseUrl").orEmpty() // not-ui
        lifecycleScope.launch {
            val line = try {
                val info = ServerChecker().use { it.check(baseUrl).info }
                val result = AppLogin().use { it.signIn(CustomTabsLoginLauncher(this@AppLoginCheckActivity), baseUrl, info.appLogin, "Emulator ${Build.MODEL}") } // not-ui
                "OK user=${result.user.username}" // not-ui
            } catch (e: AppLoginException) {
                "FAILED ${e.code}" // not-ui
            } catch (e: Exception) {
                "FAILED ${e::class.simpleName}" // not-ui
            }
            Log.i(TAG, line)
            finish()
        }
    }

    private companion object {
        const val TAG = "AppLoginCheck" // not-ui
    }
}

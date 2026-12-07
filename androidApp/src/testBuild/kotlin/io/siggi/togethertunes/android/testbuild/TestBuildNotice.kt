package io.siggi.togethertunes.android.testbuild

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.prefs.FileKeyValueStore
import io.siggi.togethertunes.shared.testbuild.TestBuildUpdates
import java.io.File

/**
 * A test build's notice that a newer test build is uploaded (PLAN.md A12, "Test builds tell when a newer test build is
 * uploaded"; for testing only). Compiled only with `-Ptogethertunes.testBuild=true`; [TestBuildInfo] (generated) holds
 * this build's number and commit. The shared [TestBuildUpdates] checks once per launch (Siggi, 2026-12-07): [onCreate]
 * of an activity that isn't being restored, in a process that hasn't checked yet; coming back from the background, a
 * rotation or a restored activity don't check again. Dismiss hides it for this launch. Update opens the APK's link in
 * the browser, which downloads it (the app never installs anything itself).
 */
internal class TestBuildNotice(private val activity: ComponentActivity) {
    private val updates = shared ?: TestBuildUpdates(
        "android", // not-ui
        TestBuildInfo.BUILD,
        versionUrl(activity),
        // What the check reports (PLAN.md A12, "Test builds report who still uses them"): model and OS version, the
        // install id in the device's prefs (MainActivity's), the *.siggi.io accounts from the stored server list.
        model = TestBuildLinks.model(Build.MANUFACTURER, Build.MODEL),
        osVersion = Build.VERSION.RELEASE ?: "", // not-ui
        prefs = FileKeyValueStore(File(activity.filesDir, "prefs").path), // not-ui
        serverListPath = File(activity.filesDir, "servers.json").path, // not-ui
    ).also { shared = it }

    /** The activity is created; [restored] when the system recreates it from saved state (not a launch). */
    fun onCreate(restored: Boolean) {
        if (!restored) updates.check()
    }

    @Composable
    fun Banner(modifier: Modifier) {
        val build by updates.available.collectAsState()
        if (build == null) return
        Snackbar(
            modifier = modifier.widthIn(max = 560.dp).testTag("testBuildNotice"), // not-ui
            action = {
                Row {
                    TextButton(onClick = { updates.dismiss() }, modifier = Modifier.testTag("testBuildDismiss")) { // not-ui
                        Text("Dismiss")
                    }
                    TextButton(onClick = { openUpdate() }, modifier = Modifier.testTag("testBuildUpdate")) { // not-ui
                        Text("Update")
                    }
                }
            },
        ) {
            Text("A newer test build is available.")
        }
    }

    private fun openUpdate() {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TestBuildLinks.UPDATE_URL)))
        } catch (_: ActivityNotFoundException) {
            // No browser: nothing to open it with.
        }
    }

    private companion object {
        /** One per process, so a recreated activity (rotation) keeps the launch's answer and dismissal. */
        var shared: TestBuildUpdates? = null

        /** A debug build's check against a local server (`am start … --es testBuildVersionUrl <url>`); never in a profile or release build. */
        const val VERSION_URL_EXTRA = "testBuildVersionUrl" // not-ui

        fun versionUrl(activity: ComponentActivity): String {
            val debuggable = (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val override = if (debuggable) activity.intent?.getStringExtra(VERSION_URL_EXTRA) else null
            return override?.takeIf { it.isNotBlank() } ?: TestBuildUpdates.VERSION_URL
        }
    }
}

/** Where Update goes on Android: the APK, opened in the browser. */
internal object TestBuildLinks {
    const val UPDATE_URL: String = TestBuildUpdates.ANDROID_APK_URL

    /** The reported model code: manufacturer and model (`Google Pixel 7`), the manufacturer once when the model names it. */
    fun model(manufacturer: String?, model: String?): String {
        val m = manufacturer?.trim().orEmpty()
        val d = model?.trim().orEmpty()
        return if (m.isEmpty() || d.startsWith(m, ignoreCase = true)) d else "$m $d".trim()
    }
}

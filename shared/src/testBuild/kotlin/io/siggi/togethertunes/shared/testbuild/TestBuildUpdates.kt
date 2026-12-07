package io.siggi.togethertunes.shared.testbuild

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.siggi.togethertunes.shared.api.appHttpClient
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext

/**
 * Tells a test build when a newer test build is uploaded (PLAN.md A12, "Test builds tell when a newer test build is
 * uploaded"; **for testing only**, it may change or go after a stable release). Compiled only into test builds
 * (`-Ptogethertunes.testBuild=true`, Xcode `TT_TEST_BUILD=YES`); every other build has none of it.
 *
 * [check] (at app start and when the app comes to the foreground) fetches [url] (`version.json`, written by the
 * session's upload scripts: `{"ios": {"build": N, "commit": "abc1234", "uploadedAtMs": T}, "android": {…}}`) with a
 * plain unauthenticated GET, at most once per hour. When [platform]'s `build` is greater than [appBuild] (this build's
 * `git rev-list --count HEAD`), [available] holds it, unless the user dismissed that build or a newer one ([dismiss],
 * remembered in [prefs]). A missing platform, bad JSON and network errors are silent. Nothing is ever downloaded.
 */
class TestBuildUpdates(
    /** `ios` or `android`: the part of `version.json` this app reads. */
    private val platform: String,
    /** This build's number (`git rev-list --count HEAD` of the commit it was built from). */
    private val appBuild: Int,
    /** This device's preferences (the dismissed build). */
    private val prefs: KeyValueStore,
    /** [VERSION_URL], or a local test server's in a debug build's check. */
    private val url: String,
    /** Ktor's `MockEngine` in tests; null for the platform's client. */
    engine: HttpClientEngine?,
    context: CoroutineContext,
    /** A monotonic clock in ms, for the hourly limit. */
    private val nowMs: () -> Double,
) {
    /** The app's own constructor: [VERSION_URL] (or [url]), the platform's HTTP client, the monotonic clock. */
    constructor(platform: String, appBuild: Int, prefs: KeyValueStore, url: String) :
        this(platform, appBuild, prefs, url, null, Dispatchers.Default, { MonotonicClock.nowMs() })

    constructor(platform: String, appBuild: Int, prefs: KeyValueStore) : this(platform, appBuild, prefs, VERSION_URL)

    private val scope = CoroutineScope(SupervisorJob() + context)
    private val http = appHttpClient(engine)
    private var lastCheckMs: Double? = null
    @Volatile private var checking = false
    @Volatile private var latest: Int? = null

    private val _available = MutableStateFlow<Int?>(null)

    /** The newer build to tell about (its number), or null: none, or the user dismissed it. */
    val available: StateFlow<Int?> = _available.asStateFlow()

    /** Checks [url] unless a check ran less than an hour ago (or is running). */
    fun check() {
        val now = nowMs()
        val last = lastCheckMs
        if (checking || (last != null && now - last < CHECK_INTERVAL_MS)) return
        lastCheckMs = now
        checking = true
        scope.launch {
            try {
                val text = withTimeoutOrNull(TIMEOUT_MS) {
                    val response = http.get(url) { header("Cache-Control", "no-cache") }
                    if (response.status.isSuccess()) response.bodyAsText() else null
                }
                val build = text?.let { newerBuild(it, platform, appBuild) }
                if (build != null && build > (latest ?: 0)) {
                    latest = build
                    show()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Silent: the notice is only a convenience.
            } finally {
                checking = false
            }
        }
    }

    /** Hides the notice until a still newer build appears. */
    fun dismiss() {
        val build = latest ?: return
        try {
            prefs.set(DISMISSED_KEY, build.toString())
        } catch (_: Exception) {
            // A failing store: hidden for this run only.
        }
        dismissedInRun = build
        show()
    }

    @Volatile private var dismissedInRun: Int? = null

    private fun show() {
        val build = latest
        val dismissed = maxOf(dismissedInRun ?: 0, storedDismissed() ?: 0)
        _available.value = if (build != null && build > appBuild && build > dismissed) build else null
    }

    private fun storedDismissed(): Int? = try {
        prefs.get(DISMISSED_KEY)?.toIntOrNull()
    } catch (_: Exception) {
        null
    }

    fun close() {
        scope.cancel()
        http.close()
    }

    companion object {
        /** Where the session's upload scripts write the uploaded test builds' numbers. */
        const val VERSION_URL: String = "https://siggi.io/togethertunes/version.json"

        /** The download page (opened when this build can't install the IPA itself). */
        const val PAGE_URL: String = "https://siggi.io/togethertunes"

        /** The Android test build (the browser downloads it; the app never installs anything itself). */
        const val ANDROID_APK_URL: String = "https://siggi.io/togethertunes/TogetherTunes.apk"

        /** The iOS test build's install link (its manifest names the IPA). */
        const val IOS_INSTALL_URL: String =
            "itms-services://?action=download-manifest&url=https://siggi.io/togethertunes/TogetherTunes.plist"

        /** The team and provisioning profile the uploaded IPAs are signed with (all of Siggi's devices). */
        const val IOS_TEAM: String = "722346X97C"
        const val IOS_PROFILE_NAME: String = "AllApps"

        /** One check per hour at most. */
        const val CHECK_INTERVAL_MS: Double = 60.0 * 60 * 1000

        private const val TIMEOUT_MS = 30_000L
        private const val DISMISSED_KEY = "testBuild.dismissedBuild"

        private val json = Json { ignoreUnknownKeys = true }

        /** [platform]'s `build` in a `version.json`, or null (bad JSON, no such platform, no number). */
        fun uploadedBuild(versionJson: String, platform: String): Int? = try {
            val root = json.parseToJsonElement(versionJson) as? JsonObject
            val part = root?.get(platform) as? JsonObject
            (part?.get("build") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        } catch (_: Exception) {
            null
        }

        /** The uploaded build of [platform] when it is newer than [appBuild], else null. */
        fun newerBuild(versionJson: String, platform: String, appBuild: Int): Int? =
            uploadedBuild(versionJson, platform)?.takeIf { it > appBuild }
    }
}

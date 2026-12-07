package io.siggi.togethertunes.shared.testbuild

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.siggi.togethertunes.shared.api.appHttpClient
import io.siggi.togethertunes.shared.prefs.KeyValueStore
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
 * [check] runs **once per launch** (Siggi, 2026-12-07: "Check and ask every time the app launches (not when it's being
 * restored from being backgrounded)"): the platform calls it when the app starts, and further calls do nothing. It
 * fetches [url] (`version.json`, written by the session's upload scripts: `{"ios": {"build": N, "commit": "abc1234",
 * "uploadedAtMs": T}, "android": {…}}`) with a plain unauthenticated GET. When [platform]'s `build` is greater than
 * [appBuild] (this build's `git rev-list --count HEAD`), [available] holds it until [dismiss]; nothing is remembered,
 * so the next launch asks again. A missing platform, bad JSON and network errors are silent. Nothing is ever downloaded.
 *
 * The GET carries a [TestBuildReport] as its query (PLAN.md A12, "Test builds report who still uses them"): install
 * id, model, OS version, build, platform and the accounts on `*.siggi.io` servers, so siggi.io's access log shows which
 * testers' devices still run test builds. A report that can't be made leaves the query out; the notice is unchanged.
 */
class TestBuildUpdates(
    /** `ios` or `android`: the part of `version.json` this app reads. */
    private val platform: String,
    /** This build's number (`git rev-list --count HEAD` of the commit it was built from). */
    private val appBuild: Int,
    /** [VERSION_URL], or a local test server's in a debug build's check. */
    private val url: String,
    /** Ktor's `MockEngine` in tests; null for the platform's client. */
    engine: HttpClientEngine?,
    context: CoroutineContext,
    /** What to report in the GET's query (made when the check runs); null or a failure: no query. */
    private val report: (suspend () -> TestBuildReport?)? = null,
) {
    /**
     * The app's own constructor: [VERSION_URL] (or [url]) and the platform's HTTP client. The platform supplies the
     * [model] code, the [osVersion], its device [prefs] (where the install id is kept) and the path of its stored
     * server list (the `*.siggi.io` accounts are read from it).
     */
    constructor(
        platform: String,
        appBuild: Int,
        url: String,
        model: String,
        osVersion: String,
        prefs: KeyValueStore?,
        serverListPath: String?,
    ) : this(platform, appBuild, url, null, Dispatchers.Default, {
        TestBuildReport(
            platform = platform,
            build = appBuild,
            installId = TestBuildReport.installId(prefs),
            model = model,
            osVersion = osVersion,
            accounts = TestBuildReport.storedAccounts(serverListPath),
        )
    })

    private val scope = CoroutineScope(SupervisorJob() + context)
    private val http = appHttpClient(engine)
    @Volatile private var checked = false

    private val _available = MutableStateFlow<Int?>(null)

    /** The newer build to tell about (its number), or null: none, or the user dismissed it in this launch. */
    val available: StateFlow<Int?> = _available.asStateFlow()

    /** Checks [url]; only the first call of this launch does anything. */
    fun check() {
        if (checked) return
        checked = true
        scope.launch {
            try {
                val query = try {
                    report?.invoke()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null // Silent: ask without it.
                }
                val target = query?.appendTo(url) ?: url
                val text = withTimeoutOrNull(TIMEOUT_MS) {
                    val response = http.get(target) { header("Cache-Control", "no-cache") }
                    if (response.status.isSuccess()) response.bodyAsText() else null
                }
                _available.value = text?.let { newerBuild(it, platform, appBuild) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Silent: the notice is only a convenience.
            }
        }
    }

    /** Hides the notice for the rest of this launch. */
    fun dismiss() {
        _available.value = null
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

        /** Siggi's team: a build signed by it can install the uploaded IPA over itself (Siggi, 2026-12-07: team only). */
        const val IOS_TEAM: String = "722346X97C"

        private const val TIMEOUT_MS = 30_000L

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

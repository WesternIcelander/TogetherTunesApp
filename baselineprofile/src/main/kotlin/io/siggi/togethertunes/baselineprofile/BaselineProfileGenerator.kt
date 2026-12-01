package io.siggi.togethertunes.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the app's baseline profile: startup, signing in, flinging the library's songs, a long playlist,
 * the Rooms list and the queue, and opening Now Playing.
 *
 * Needs a test server (tools/testserver.sh) that the device reaches at [baseUrl] (adb reverse) and its
 * fixture user A, passed as instrumentation arguments by `tools/android-baselineprofile.sh`:
 * `ttBaseUrl`, `ttUser`, `ttPassword`. The script also makes the long lists ("Long Playlist", many rooms)
 * with `tools/android-scrollperf.py --lists-only`.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    private val args = InstrumentationRegistry.getArguments()
    private val baseUrl = (args.getString("ttBaseUrl") ?: error("ttBaseUrl is missing")).trimEnd('/')
    private val user = args.getString("ttUser") ?: error("ttUser is missing")
    private val password = args.getString("ttPassword") ?: error("ttPassword is missing")

    @Test
    fun generate() = rule.collect(packageName = PACKAGE, includeInStartupProfile = true) {
        pressHome()
        startActivityAndWait()
        signInIfNeeded()
        device.wait(Until.hasObject(By.res("narrow.tabs")), TIMEOUT)

        // The library's songs.
        openLibrary()
        tap("narrow.lib./songs")
        waitForList()
        fling("narrow.list")

        // The long playlist, then playing it (alone) and its queue.
        openLibrary()
        device.wait(Until.findObject(By.text(LONG_PLAYLIST)), TIMEOUT)?.let(::clickFresh)
        waitForList()
        fling("narrow.list")
        val playing = device.hasObject(By.res("mini.title"))
        if (!playing) device.wait(Until.findObject(By.res("list.addAll.inOrder")), TIMEOUT)?.let(::clickFresh)
        device.wait(Until.hasObject(By.res("mini.title")), TIMEOUT)

        // The Rooms list and the room's queue.
        tap("narrow.tab.ROOM")
        tap("narrow.subtab.ROOMS")
        device.waitForIdle()
        flingAny()
        tap("narrow.subtab.THIS_ROOM")
        device.waitForIdle()
        flingAny()

        // Now Playing, and back.
        device.wait(Until.findObject(By.res("mini.player")), TIMEOUT)?.let(::clickFresh)
        device.waitForIdle()
        Thread.sleep(1500)
        device.pressBack()
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.signInIfNeeded() {
        val address = device.wait(Until.findObject(By.res("servers.address")), 5_000) ?: return
        address.click()
        address.text = baseUrl
        device.pressBack() // the keyboard
        tap("servers.add")
        tap("signIn.secondary")
        val code = device.wait(Until.findObject(By.res("deviceLogin.userCode")), TIMEOUT)
            ?: error("no sign-in code on screen")
        val userCode = code.text?.takeIf { it.isNotBlank() }
            ?: device.findObjects(By.text(java.util.regex.Pattern.compile("[A-Z0-9]{4}-[A-Z0-9]{4}"))).firstOrNull()?.text
            ?: error("no sign-in code on screen")
        approve(userCode)
        device.wait(Until.hasObject(By.res("narrow.tabs")), 60_000) || error("not signed in")
    }

    /** The /link page's Allow, by a cookie session of the fixture user. */
    private fun approve(userCode: String) {
        val login = post("/api/auth/login", JSONObject().put("username", user).put("password", password), null)
        val cookie = login.headerFields["Set-Cookie"].orEmpty().map { it.substringBefore(';') }.firstOrNull { it.startsWith("sid=") }
            ?: error("no session cookie (HTTP ${login.responseCode})")
        val approve = post("/api/oauth/device/approve", JSONObject().put("user_code", userCode).put("decision", "allow"), cookie)
        check(approve.responseCode == 200) { "approve: HTTP ${approve.responseCode}" }
    }

    private fun post(path: String, body: JSONObject, cookie: String?): HttpURLConnection {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Origin", baseUrl)
        if (cookie != null) c.setRequestProperty("Cookie", cookie)
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        c.responseCode
        return c
    }

    private fun MacrobenchmarkScope.openLibrary() {
        tap("narrow.tab.LIBRARY")
        repeat(4) {
            val back = device.wait(Until.findObject(By.res("narrow.back")), 1_000) ?: return
            clickFresh(back)
            device.waitForIdle()
        }
    }

    /** A list that couldn't load (a stale keep-alive connection's 408): Try again. */
    private fun MacrobenchmarkScope.waitForList() {
        device.wait(Until.hasObject(By.res("narrow.list")), TIMEOUT)
        repeat(3) {
            val retry = device.wait(Until.findObject(By.res("list.retry")), 1_500) ?: return
            clickFresh(retry)
            device.waitForIdle()
        }
    }

    private fun MacrobenchmarkScope.tap(tag: String) {
        repeat(5) {
            val node = device.wait(Until.findObject(By.res(tag)), TIMEOUT) ?: error("not on screen: $tag")
            if (clickFresh(node)) {
                device.waitForIdle()
                return
            }
        }
        error("couldn't tap $tag")
    }

    /** Clicks [node] unless it went away meanwhile (the list recomposed); false then. */
    private fun clickFresh(node: UiObject2): Boolean = try {
        node.click()
        true
    } catch (_: StaleObjectException) {
        false
    }

    private fun MacrobenchmarkScope.fling(tag: String) {
        val list = device.wait(Until.findObject(By.res(tag)), TIMEOUT) ?: return
        flingList(list)
    }

    private fun MacrobenchmarkScope.flingAny() {
        val list = device.findObject(By.scrollable(true)) ?: return
        flingList(list)
    }

    private fun MacrobenchmarkScope.flingList(list: UiObject2) {
        try {
            // Keep clear of the edges (system gestures).
            list.setGestureMargin(device.displayWidth / 5)
            repeat(3) { list.fling(Direction.DOWN); device.waitForIdle() }
            repeat(3) { list.fling(Direction.UP); device.waitForIdle() }
        } catch (_: StaleObjectException) {
            // The list was replaced while flinging; what ran so far is recorded.
        }
    }

    private companion object {
        const val PACKAGE = "io.siggi.togethertunes"
        const val LONG_PLAYLIST = "Long Playlist"
        const val TIMEOUT = 20_000L
    }
}

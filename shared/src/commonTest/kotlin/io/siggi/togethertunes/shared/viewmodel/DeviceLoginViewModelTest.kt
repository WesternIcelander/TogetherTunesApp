package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.DeviceLogin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceLoginViewModelTest {
    private val base = "https://tunes.example"
    private val info = AppLoginInfo(deviceAuthorization = "$base/api/oauth/device", token = "$base/api/oauth/token")
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val tokenJson = """{"access_token":"tok_x","token_type":"Bearer","expires_in":60,"user":{"id":"u1","username":"bob"}}"""

    private fun codeJson(n: Int) =
        """{"device_code":"dc$n","user_code":"BCDF-GHJ$n","verification_uri":"$base/link","verification_uri_complete":"$base/link?code=BCDF-GHJ$n","expires_in":60,"interval":5}"""

    private fun oauth(error: String, description: String = "") = """{"error":"$error","error_description":"$description"}"""

    /** A view model whose server answers the token polls with [polls] in order (`null` = network failure). */
    private fun TestScope.viewModel(
        polls: List<Pair<Int, String>?>,
        codeStatus: Int = 200,
        signedIn: MutableList<AppLoginResult> = mutableListOf(),
    ): DeviceLoginViewModel {
        val queue = ArrayDeque(polls)
        var codes = 0
        // The engine runs on the test scheduler, so virtual time waits for its answers.
        val engine = MockEngine(MockEngineConfig().apply { dispatcher = UnconfinedTestDispatcher(testScheduler) }.also { config -> config.addHandler { request ->
            if (request.url.encodedPath == "/api/oauth/device") {
                codes++
                if (codeStatus != 200) return@addHandler respond(oauth("invalid_client", "No."), HttpStatusCode.fromValue(codeStatus), json)
                return@addHandler respond(codeJson(codes), HttpStatusCode.OK, json)
            }
            val (status, body) = queue.removeFirst() ?: throw RuntimeException("down")
            respond(body, HttpStatusCode.fromValue(status), json)
        } })
        return DeviceLoginViewModel(base, info, "Android TV", backgroundScope, DeviceLogin(engine), testScheduler.timeSource) {
            signedIn += it
        }
    }

    private val pending = 400 to oauth("authorization_pending")

    /**
     * Waits for the next state of type [T]. The HTTP answers come from the engine's own threads, so the
     * tests wait for states instead of only advancing virtual time (runTest still skips the delays).
     */
    private suspend inline fun <reified T : DeviceLoginState> DeviceLoginViewModel.await(): T =
        state.first { it is T } as T

    @Test
    fun showsTheCodeThenSignsIn() = runTest {
        val signedIn = mutableListOf<AppLoginResult>()
        val vm = viewModel(listOf(pending, 200 to tokenJson), signedIn = signedIn)
        assertEquals(DeviceLoginState.Idle, vm.state.value)
        vm.start()
        assertEquals(DeviceLoginState.RequestingCode, vm.state.value)
        val showing = vm.await<DeviceLoginState.ShowingCode>()
        assertEquals("BCDF-GHJ1", showing.userCode)
        assertEquals("$base/link", showing.link)
        assertEquals("tunes.example/link", showing.linkText)
        assertEquals("$base/link?code=BCDF-GHJ1", showing.qrLink)
        val qr = assertNotNull(showing.qr)
        assertEquals(qr.rows(), io.siggi.togethertunes.shared.qr.QrCode.encode(showing.qrLink)!!.rows())
        val done = vm.await<DeviceLoginState.SignedIn>()
        assertEquals("bob", done.result.user.username)
        assertEquals(listOf("u1"), signedIn.map { it.user.id })
        // Signed in: start does nothing more.
        vm.start()
        assertIs<DeviceLoginState.SignedIn>(vm.state.value)
    }

    @Test
    fun expiredOffersANewCode() = runTest {
        val vm = viewModel(List(3) { pending } + listOf(400 to oauth("expired_token")) + listOf(200 to tokenJson))
        vm.start()
        val failed = vm.await<DeviceLoginState.Failed>()
        assertEquals("expired_token", failed.code)
        assertEquals(DeviceLoginViewModel.EXPIRED, failed.message)
        assertEquals(DeviceLoginViewModel.GET_NEW_CODE, failed.startAgainLabel)
        // Start again: a new code.
        vm.start()
        assertEquals("BCDF-GHJ2", vm.await<DeviceLoginState.ShowingCode>().userCode)
    }

    @Test
    fun deniedStopsWithoutStartAgain() = runTest {
        val vm = viewModel(listOf(400 to oauth("access_denied")))
        vm.start()
        val failed = vm.await<DeviceLoginState.Failed>()
        assertEquals("access_denied", failed.code)
        assertEquals(DeviceLoginViewModel.DENIED, failed.message)
        assertNull(failed.startAgainLabel)
    }

    @Test
    fun invalidGrantShowsTheServersError() = runTest {
        val vm = viewModel(listOf(400 to oauth("invalid_grant", "This account is disabled.")))
        vm.start()
        val failed = vm.await<DeviceLoginState.Failed>()
        assertEquals("invalid_grant", failed.code)
        assertEquals("This account is disabled.", failed.message)
        assertNull(failed.startAgainLabel)
    }

    @Test
    fun codeRequestFailureCanBeTriedAgain() = runTest {
        val vm = viewModel(emptyList(), codeStatus = 401)
        vm.start()
        val failed = vm.await<DeviceLoginState.Failed>()
        assertEquals("invalid_client", failed.code)
        assertEquals("No.", failed.message)
        assertEquals(DeviceLoginViewModel.TRY_AGAIN, failed.startAgainLabel)
    }

    @Test
    fun connectionProblemShownWhilePollingGoesOn() = runTest {
        val vm = viewModel(listOf(null, pending, 200 to tokenJson))
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.state.collect { if (it is DeviceLoginState.ShowingCode) seen += it.connectionProblem }
        }
        vm.start()
        vm.await<DeviceLoginState.SignedIn>()
        assertEquals(listOf(false, true, false), seen)
    }

    @Test
    fun cancelStopsPolling() = runTest {
        val vm = viewModel(listOf(pending))
        vm.start()
        vm.await<DeviceLoginState.ShowingCode>()
        vm.cancel()
        assertEquals(DeviceLoginState.Idle, vm.state.value)
        delay(60_000) // a poll would take the only answer, and the next one fail on the empty queue
        assertEquals(DeviceLoginState.Idle, vm.state.value)
    }

    @Test
    fun signInChoices() {
        val normal = SignInChoices(leadWithCode = false)
        assertEquals(SignInMethod.BROWSER, normal.primary)
        assertEquals(SignInMethod.CODE, normal.secondary)
        assertEquals("Sign in", normal.primaryLabel)
        assertEquals("Sign in with a code", normal.secondaryLabel)
        val headset = SignInChoices(leadWithCode = true)
        assertEquals(SignInMethod.CODE, headset.primary)
        assertEquals(SignInMethod.BROWSER, headset.secondary)
        assertEquals("Sign in with a code", headset.primaryLabel)
        assertEquals("Sign in with the browser on this device", headset.secondaryLabel)
    }

    @Test
    fun displayLink() {
        assertEquals("tunes.example/link", DeviceLoginViewModel.displayLink("https://tunes.example/link"))
        assertEquals("http://192.168.1.5:8080/link", DeviceLoginViewModel.displayLink("http://192.168.1.5:8080/link"))
    }
}

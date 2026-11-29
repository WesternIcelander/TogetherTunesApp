package io.siggi.togethertunes.android

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import io.siggi.togethertunes.android.device.DeviceProfile
import io.siggi.togethertunes.android.login.CustomTabsLoginLauncher
import io.siggi.togethertunes.shared.api.model.ServerInfo
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginException
import io.siggi.togethertunes.shared.auth.signIn
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.viewmodel.DeviceLoginViewModel
import io.siggi.togethertunes.shared.viewmodel.SignInChoices
import io.siggi.togethertunes.shared.viewmodel.SignInMethod
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.login.DeviceCodeLogin
import io.siggi.togethertunes.ui.login.SignInOptions
import kotlinx.coroutines.launch

/**
 * Debug builds only: the sign-in choices and "Sign in with a code" against a server, for an agent driving
 * the emulator (scaffolding until the real sign-in screen). Start it with
 * `adb shell am start -n io.siggi.togethertunes/io.siggi.togethertunes.android.DeviceLoginCheckActivity --es baseUrl http://127.0.0.1:PORT`
 * (`--ez leadWithCode true|false` overrides the device detection, `--ez code true` opens the code screen
 * at once) and read `adb logcat -s DeviceLoginCheck`: the detected device, then `OK user=<username>` or
 * `FAILED <code>`. Nothing secret is logged and the token isn't stored.
 */
class DeviceLoginCheckActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val baseUrl = intent.getStringExtra("baseUrl").orEmpty() // not-ui
        val profile = DeviceProfile.current(this)
        Log.i(TAG, "device kind=${profile.kind} rule=${profile.rule} name=${profile.name}") // not-ui
        val choices = if (intent.hasExtra("leadWithCode")) SignInChoices(intent.getBooleanExtra("leadWithCode", false)) else profile.signInChoices // not-ui
        val openCode = intent.getBooleanExtra("code", false) // not-ui
        setContent {
            TogetherTunesTheme {
                Surface(Modifier.fillMaxSize()) {
                    var info by remember { mutableStateOf<ServerInfo?>(null) }
                    var codeScreen by remember { mutableStateOf<DeviceLoginViewModel?>(null) }
                    LaunchedEffect(Unit) {
                        info = try {
                            ServerChecker().use { it.check(baseUrl).info }
                        } catch (e: Exception) {
                            Log.i(TAG, "FAILED server ${e::class.simpleName}") // not-ui
                            null
                        }
                    }
                    val server = info
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                        val vm = codeScreen
                        if (server == null) return@Box
                        fun openCodeScreen() {
                            codeScreen = DeviceLoginViewModel(server.publicBaseUrl, server.appLogin, profile.name, lifecycleScope) { result ->
                                Log.i(TAG, "OK user=${result.user.username}") // not-ui
                            }.also { it.start() }
                        }
                        if (vm == null) {
                            LaunchedEffect(Unit) { if (openCode) openCodeScreen() }
                            SignInOptions(choices, onChoose = { method ->
                                when (method) {
                                    SignInMethod.CODE -> openCodeScreen()
                                    SignInMethod.BROWSER -> lifecycleScope.launch {
                                        val line = try {
                                            val r = AppLogin().use {
                                                it.signIn(CustomTabsLoginLauncher(this@DeviceLoginCheckActivity), server.publicBaseUrl, server.appLogin, profile.name)
                                            }
                                            "OK user=${r.user.username}" // not-ui
                                        } catch (e: AppLoginException) {
                                            "FAILED ${e.code}" // not-ui
                                        }
                                        Log.i(TAG, line)
                                    }
                                }
                            })
                        } else {
                            val state by vm.state.collectAsState()
                            LaunchedEffect(state) { Log.i(TAG, "state ${state::class.simpleName}") } // not-ui
                            DeviceCodeLogin(state, onStartAgain = vm::start, onCancel = { vm.cancel(); codeScreen = null })
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "DeviceLoginCheck" // not-ui
    }
}

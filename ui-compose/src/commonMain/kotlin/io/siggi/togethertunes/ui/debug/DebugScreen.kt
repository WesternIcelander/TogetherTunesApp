package io.siggi.togethertunes.ui.debug

import io.siggi.togethertunes.ui.icons.AppLogo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.viewmodel.DebugRoom
import io.siggi.togethertunes.shared.viewmodel.DebugScreen
import io.siggi.togethertunes.shared.viewmodel.DebugServer
import io.siggi.togethertunes.shared.viewmodel.DebugViewModel
import io.siggi.togethertunes.shared.viewmodel.DebugViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.SignInMethod
import io.siggi.togethertunes.ui.login.DeviceCodeLogin
import io.siggi.togethertunes.ui.login.SignInOptions

/** What the debug screen's buttons do ([DebugViewModel] in the apps; tests record the calls). */
interface DebugActions {
    fun addServer(input: String)
    fun openServer(serverId: String)
    fun removeServer(serverId: String)
    fun back()
    fun signIn(method: SignInMethod)
    fun cancelCode()
    fun refreshRooms()
    fun signOut()
    fun join(room: DebugRoom)
    fun play()
    fun pause()
    fun next()
    fun moveSoundHere()
    fun setAudioOnly(on: Boolean)
    fun leave()
}

/** [vm]'s actions; the browser sign-in goes through [launcher]. */
fun debugActions(vm: DebugViewModel, launcher: AppLoginLauncher): DebugActions = object : DebugActions {
    override fun addServer(input: String) = vm.addServer(input)
    override fun openServer(serverId: String) = vm.openServer(serverId)
    override fun removeServer(serverId: String) = vm.removeServer(serverId)
    override fun back() = vm.back()
    override fun signIn(method: SignInMethod) = when (method) {
        SignInMethod.BROWSER -> vm.signInWithBrowser(launcher)
        SignInMethod.CODE -> vm.signInWithCode()
    }
    override fun cancelCode() = vm.cancelCode()
    override fun refreshRooms() = vm.refreshRooms()
    override fun signOut() = vm.signOut()
    override fun join(room: DebugRoom) = vm.join(room)
    override fun play() = vm.play()
    override fun pause() = vm.pause()
    override fun next() = vm.next()
    override fun moveSoundHere() = vm.moveSoundHere()
    override fun setAudioOnly(on: Boolean) = vm.setAudioOnly(on)
    override fun leave() = vm.leave()
}

/**
 * The A3 debug screen (temporary scaffolding; A4's frame replaces it and keeps it in a debug menu) on
 * [vm], started here and closed when it leaves the composition. [video] draws the platform's player
 * picture (Android's and the desktop's `PlayerVideo`).
 */
@Composable
fun DebugScreen(
    vm: DebugViewModel,
    launcher: AppLoginLauncher,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(vm) {
        vm.start()
        onDispose { vm.close() }
    }
    val state by vm.state.collectAsState()
    val actions = remember(vm, launcher) { debugActions(vm, launcher) }
    DebugScreenContent(state, actions, video, modifier)
}

/** The debug screen for [state]. */
@Composable
fun DebugScreenContent(
    state: DebugScreen,
    actions: DebugActions,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // The sign-in screens show the logo (the colour or the flat one, as the last account chose).
                if (state is DebugScreen.Servers || state is DebugScreen.SignIn) AppLogo(64.dp, Modifier.align(Alignment.CenterHorizontally))
                when (state) {
                    DebugScreen.Loading -> CircularProgressIndicator()
                    is DebugScreen.Servers -> Servers(state, actions)
                    is DebugScreen.SignIn -> SignIn(state, actions)
                    is DebugScreen.Rooms -> Rooms(state, actions)
                    is DebugScreen.Listening -> Listening(state, actions, video)
                }
            }
        }
    }
}

@Composable
private fun Header(title: String, onBack: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onBack != null) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("debug.back")) { Text(T.BACK) } // not-ui
        }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun ErrorText(error: String?) {
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("debug.error")) // not-ui
}

@Composable
private fun Servers(state: DebugScreen.Servers, actions: DebugActions) {
    Header(T.TITLE + " · " + T.SERVERS, null)
    var input by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(T.SERVER_ADDRESS) },
            singleLine = true,
            enabled = !state.busy,
            modifier = Modifier.weight(1f).testTag("debug.address"), // not-ui
        )
        Button(onClick = { actions.addServer(input) }, enabled = !state.busy && input.isNotBlank(), modifier = Modifier.testTag("debug.add")) { // not-ui
            Text(T.ADD_SERVER)
        }
    }
    if (state.busy) CircularProgressIndicator()
    ErrorText(state.error)
    if (state.servers.isEmpty()) Text(T.NO_SERVERS)
    for (s in state.servers) ServerRow(s, actions)
}

@Composable
private fun ServerRow(s: DebugServer, actions: DebugActions) {
    Row(
        Modifier.fillMaxWidth().clickable { actions.openServer(s.id) }.padding(vertical = 8.dp).testTag("debug.server"), // not-ui
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.name, style = MaterialTheme.typography.titleMedium)
            Text(if (s.signedIn) s.account.orEmpty() else T.NOT_SIGNED_IN, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { actions.removeServer(s.id) }) { Text(T.REMOVE) }
    }
    HorizontalDivider()
}

@Composable
private fun SignIn(state: DebugScreen.SignIn, actions: DebugActions) {
    Header(state.server.name, actions::back)
    val code = state.code
    if (code != null) {
        val codeState by code.state.collectAsState()
        Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            DeviceCodeLogin(codeState, onStartAgain = code::start, onCancel = actions::cancelCode)
        }
    } else {
        if (state.busy) CircularProgressIndicator()
        SignInOptions(state.choices, onChoose = actions::signIn, modifier = Modifier.fillMaxWidth())
    }
    ErrorText(state.error)
}

@Composable
private fun Rooms(state: DebugScreen.Rooms, actions: DebugActions) {
    Header(state.server.name + " · " + T.ROOMS, actions::back)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(state.server.account.orEmpty(), modifier = Modifier.weight(1f))
        OutlinedButton(onClick = actions::refreshRooms) { Text(T.REFRESH) }
        OutlinedButton(onClick = actions::signOut) { Text(T.SIGN_OUT) }
    }
    if (state.loading) CircularProgressIndicator()
    ErrorText(state.error)
    if (!state.loading && state.rooms.isEmpty() && state.error == null) Text(T.NO_ROOMS)
    LazyColumn {
        items(state.rooms, key = { it.id }) { r ->
            Column(Modifier.fillMaxWidth().clickable { actions.join(r) }.padding(vertical = 10.dp).testTag("debug.room")) { // not-ui
                Text(r.name, style = MaterialTheme.typography.titleMedium)
                Text(r.slug + " · " + r.details, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun Listening(state: DebugScreen.Listening, actions: DebugActions, video: @Composable (Modifier) -> Unit) {
    Header(state.roomName, actions::leave)
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
        video(Modifier.fillMaxSize())
        // The debug overlay over the picture.
        Column(Modifier.align(Alignment.TopStart).background(Color.Black.copy(alpha = 0.55f)).padding(6.dp).testTag("debug.overlay")) { // not-ui
            for (line in state.debugLines) {
                Text(line, color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 13.sp)
            }
        }
    }
    Text(state.title ?: if (state.connected) T.NOTHING_PLAYING else T.CONNECTING, style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (state.canControl) {
            if (state.playing) {
                Button(onClick = actions::pause, modifier = Modifier.testTag("debug.pause")) { Text(T.PAUSE) } // not-ui
            } else {
                Button(onClick = actions::play, modifier = Modifier.testTag("debug.play")) { Text(T.PLAY) } // not-ui
            }
            OutlinedButton(onClick = actions::next, modifier = Modifier.testTag("debug.next")) { Text(T.NEXT) } // not-ui
        }
        if (state.soundElsewhere) {
            OutlinedButton(onClick = actions::moveSoundHere, modifier = Modifier.testTag("debug.moveHere")) { Text(T.MOVE_PLAYER_HERE) } // not-ui
        }
    }
    if (state.audioOnlyToggle) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = state.audioOnly, onCheckedChange = actions::setAudioOnly, modifier = Modifier.testTag("debug.audioOnly")) // not-ui
            Text(T.AUDIO_ONLY)
        }
    }
    ErrorText(state.error)
}

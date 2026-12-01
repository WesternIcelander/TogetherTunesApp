package io.siggi.togethertunes.ui.servers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.viewmodel.DeviceLoginState
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.ServerAccountRow
import io.siggi.togethertunes.shared.viewmodel.ServerRow
import io.siggi.togethertunes.shared.viewmodel.ServersSignIn
import io.siggi.togethertunes.shared.viewmodel.ServersState
import io.siggi.togethertunes.shared.viewmodel.ServersViewModel
import io.siggi.togethertunes.shared.viewmodel.ServersViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.SignInMethod
import io.siggi.togethertunes.ui.frame.FrameIcons
import io.siggi.togethertunes.ui.frame.LetterAvatar
import io.siggi.togethertunes.ui.icons.AppLogo
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.ui.login.DeviceCodeLogin
import io.siggi.togethertunes.ui.login.SignInOptions

/** What the servers screen's controls do ([ServersViewModel] in the apps; tests record the calls). */
interface ServersActions {
    fun addServer(input: String)
    fun choose(account: ServerAccountRow)
    fun signIn(server: ServerRow)
    fun logOut(account: ServerAccountRow)
    fun rename(server: ServerRow, name: String)
    fun remove(server: ServerRow)
    fun closeSignIn()
    fun signInWith(method: SignInMethod)
    fun cancelCode()
}

/** [vm]'s actions; the browser sign-in goes through [launcher]. */
fun serversActions(vm: ServersViewModel, launcher: AppLoginLauncher): ServersActions = object : ServersActions {
    override fun addServer(input: String) = vm.addServer(input)
    override fun choose(account: ServerAccountRow) = vm.choose(account.serverId, account.userId)
    override fun signIn(server: ServerRow) = vm.signIn(server.id)
    override fun logOut(account: ServerAccountRow) = vm.logOut(account.serverId, account.userId)
    override fun rename(server: ServerRow, name: String) = vm.rename(server.id, name)
    override fun remove(server: ServerRow) = vm.removeServer(server.id)
    override fun closeSignIn() = vm.closeSignIn()
    override fun signInWith(method: SignInMethod) = when (method) {
        SignInMethod.BROWSER -> vm.signInWithBrowser(launcher)
        SignInMethod.CODE -> vm.signInWithCode()
    }
    override fun cancelCode() = vm.cancelCode()
}

/**
 * The servers and accounts screen on [vm]: the sign-in when [onClose] is null (with the logo), else over the frame
 * with Done. The view model belongs to the app (it isn't closed here).
 */
@Composable
fun ServersScreen(vm: ServersViewModel, launcher: AppLoginLauncher, onClose: (() -> Unit)?, modifier: Modifier = Modifier) {
    val state by vm.state.collectAsState()
    val actions = remember(vm, launcher) { serversActions(vm, launcher) }
    ServersContent(state, actions, onClose, modifier)
}

/** The dialogs the list asks with. */
private sealed class ServersDialog {
    data class LogOut(val account: ServerAccountRow, val server: ServerRow) : ServersDialog()
    data class Remove(val server: ServerRow) : ServersDialog()
    data class Rename(val server: ServerRow) : ServersDialog()
}

/** The servers screen for [state]. */
@Composable
fun ServersContent(state: ServersState, actions: ServersActions, onClose: (() -> Unit)?, modifier: Modifier = Modifier) {
    var dialog by remember { mutableStateOf<ServersDialog?>(null) }
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            // The title (and Done) stay put while the list scrolls.
            Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) { Head(onClose) }
            LazyColumn(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f).testTag("servers.list"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val signIn = state.signIn
                when {
                    state.loading -> item(key = "loading") { CircularProgressIndicator() }
                    signIn != null -> item(key = "signIn:" + signIn.server.id) { SignInPage(signIn, actions) }
                    else -> {
                        state.notice?.let { n -> item(key = "notice") { Text(n, modifier = Modifier.testTag("servers.notice")) } }
                        state.error?.let { e -> item(key = "error") { ErrorText(e, "servers.error") } }
                        if (state.servers.isEmpty()) item(key = "empty") { Text(T.NO_SERVERS) }
                        items(state.servers, key = { "server:" + it.id }) { server ->
                            ServerCard(server, state.busy, actions) { dialog = it }
                        }
                        item(key = "add") { AddServer(state, actions) }
                    }
                }
            }
        }
    }
    when (val d = dialog) {
        null -> Unit
        is ServersDialog.LogOut -> Confirm(T.logOutQuestion(d.account, d.server), T.LOG_OUT, { dialog = null }) {
            dialog = null
            actions.logOut(d.account)
        }
        is ServersDialog.Remove -> Confirm(T.removeQuestion(d.server), T.REMOVE, { dialog = null }) {
            dialog = null
            actions.remove(d.server)
        }
        is ServersDialog.Rename -> RenameDialog(d.server, { dialog = null }) { name ->
            dialog = null
            actions.rename(d.server, name)
        }
    }
}

@Composable
private fun Head(onClose: (() -> Unit)?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        // The sign-in shows the logo (the colour or the flat one, as the last account chose).
        if (onClose == null) AppLogo(64.dp, Modifier.padding(bottom = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(T.TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (onClose != null) TextButton(onClick = onClose, modifier = Modifier.testTag("servers.done")) { Text(T.DONE) }
        }
    }
}

@Composable
private fun ErrorText(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(tag))
}

@Composable
private fun ServerCard(server: ServerRow, busy: Boolean, actions: ServersActions, ask: (ServersDialog) -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth().testTag("servers.server")) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ServerIcon(server.iconUrl)
            Column(Modifier.weight(1f)) {
                Text(server.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (server.address != server.name) {
                    Text(server.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            ServerMenu(server, busy, actions, ask)
        }
        if (server.accounts.isEmpty()) {
            Text(T.NO_ACCOUNTS, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        for (a in server.accounts) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            AccountRow(a, busy, actions) { ask(ServersDialog.LogOut(a, server)) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
            TextButton(onClick = { actions.signIn(server) }, enabled = !busy, modifier = Modifier.testTag("servers.signIn")) {
                Text(if (server.accounts.isEmpty()) T.SIGN_IN else T.SIGN_IN_ANOTHER)
            }
        }
    }
}

@Composable
private fun ServerIcon(url: String?) {
    if (url == null) return
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(6.dp))) {
        AsyncImage(model = url, contentDescription = null, modifier = Modifier.size(32.dp))
    }
    Spacer(Modifier.width(12.dp))
}

@Composable
private fun ServerMenu(server: ServerRow, busy: Boolean, actions: ServersActions, ask: (ServersDialog) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = !busy, modifier = Modifier.testTag("servers.menu")) {
            TTIcon(IconName.MORE, contentDescription = server.name)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(T.SIGN_IN_ANOTHER) }, onClick = { open = false; actions.signIn(server) })
            DropdownMenuItem(text = { Text(T.RENAME) }, onClick = { open = false; ask(ServersDialog.Rename(server)) },
                modifier = Modifier.testTag("servers.rename"))
            DropdownMenuItem(text = { Text(T.REMOVE_SERVER) }, onClick = { open = false; ask(ServersDialog.Remove(server)) },
                modifier = Modifier.testTag("servers.remove"))
        }
    }
}

@Composable
private fun AccountRow(a: ServerAccountRow, busy: Boolean, actions: ServersActions, onLogOut: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !busy && !a.inUse) { actions.choose(a) }
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp).testTag("servers.account"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LetterAvatar(a.letter, a.colour, 36.dp, "servers.avatar")
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                a.username + " · " + a.status,
                style = MaterialTheme.typography.bodySmall,
                color = if (a.signedIn) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("servers.status"),
            )
        }
        when {
            !a.signedIn -> TextButton(onClick = { actions.choose(a) }, enabled = !busy) { Text(T.SIGN_IN_AGAIN) }
            !a.inUse -> TextButton(onClick = { actions.choose(a) }, enabled = !busy, modifier = Modifier.testTag("servers.switch")) { Text(T.SWITCH) }
        }
        TextButton(onClick = onLogOut, enabled = !busy, modifier = Modifier.testTag("servers.logOut")) { Text(T.LOG_OUT) }
    }
}

@Composable
private fun AddServer(state: ServersState, actions: ServersActions) {
    var input by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(T.ADD_SERVER, style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(T.SERVER_ADDRESS) },
                singleLine = true,
                enabled = !state.adding,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { actions.addServer(input) }),
                modifier = Modifier.weight(1f).testTag("servers.address"),
            )
            Button(onClick = { actions.addServer(input) }, enabled = !state.adding && input.isNotBlank(), modifier = Modifier.testTag("servers.add")) {
                Text(T.ADD_SERVER)
            }
        }
        Text(T.ADDRESS_HINT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.adding) CircularProgressIndicator(Modifier.size(24.dp))
        state.addError?.let { ErrorText(it, "servers.addError") }
    }
}

@Composable
private fun SignInPage(si: ServersSignIn, actions: ServersActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = actions::closeSignIn, modifier = Modifier.testTag("servers.back")) {
                Icon(FrameIcons.ArrowBack, contentDescription = T.BACK)
            }
            ServerIcon(si.server.iconUrl)
            Column(Modifier.weight(1f)) {
                Text(si.server.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(si.server.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val code = si.code
        if (code != null) {
            val codeState by code.state.collectAsState(DeviceLoginState.Idle)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                DeviceCodeLogin(codeState, onStartAgain = code::start, onCancel = actions::cancelCode)
            }
        } else {
            Text(si.hint, modifier = Modifier.testTag("servers.hint"))
            if (si.busy) CircularProgressIndicator()
            SignInOptions(si.choices, onChoose = actions::signInWith, modifier = Modifier.fillMaxWidth())
        }
        si.error?.let { ErrorText(it, "servers.signInError") }
    }
}

@Composable
private fun Confirm(text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("servers.confirm")) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(T.CANCEL) } },
    )
}

@Composable
private fun RenameDialog(server: ServerRow, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember(server.id) { mutableStateOf(server.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(T.RENAME_SERVER) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(T.SERVER_NAME) },
                placeholder = { Text(server.address) },
                singleLine = true,
                modifier = Modifier.testTag("servers.name"),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name) }, modifier = Modifier.testTag("servers.save")) { Text(T.SAVE) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(T.CANCEL) } },
    )
}

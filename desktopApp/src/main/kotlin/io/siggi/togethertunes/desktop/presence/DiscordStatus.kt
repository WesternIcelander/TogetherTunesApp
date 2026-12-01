package io.siggi.togethertunes.desktop.presence

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.presence.DiscordIpcTransport
import io.siggi.togethertunes.shared.presence.PresenceActivity
import io.siggi.togethertunes.shared.presence.PresenceController
import io.siggi.togethertunes.shared.presence.PresenceTransport
import io.siggi.togethertunes.shared.viewmodel.AppScreen
import io.siggi.togethertunes.shared.viewmodel.AppViewModel
import io.siggi.togethertunes.shared.viewmodel.DiscordStatusLabels
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The Discord status on the desktop (Windows, Linux; PLAN.md A9): the shared [PresenceController] on Discord's IPC
 * sockets, fed with what the frame shown is heard playing ([FrameViewModel.presence]); signing out (no frame) clears
 * it, and quitting closes the connection, which clears it on Discord's side.
 */
object DiscordStatus {
    /** The controller, started; null when this build has no application ID. */
    fun start(
        scope: CoroutineScope,
        prefs: KeyValueStore,
        applicationId: String = DiscordConfig.APPLICATION_ID,
        transport: PresenceTransport = DiscordIpcTransport(),
    ): PresenceController? {
        if (applicationId.isEmpty()) return null
        return PresenceController(
            applicationId = applicationId,
            transport = transport,
            store = prefs,
            scope = scope,
            pid = DiscordIpcTransport.pid(),
            log = { System.err.println(it) },
        ).also { it.start() }
    }

    /** Follows the frame shown in [app] (also while the window is in the background). */
    fun follow(scope: CoroutineScope, app: AppViewModel, controller: PresenceController): Job = scope.launch {
        activities(app.screen.map { (it as? AppScreen.Frame)?.frame }).collect { controller.show(it) }
    }

    /** The frame's status, null while there's no frame (signed out, the server list). */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun activities(frames: Flow<FrameViewModel?>): Flow<PresenceActivity?> =
        frames.distinctUntilChanged().flatMapLatest { f -> f?.presence ?: flowOf(null) }
}

/**
 * The first-time question (PLAN.md A9): asked once, the first time Discord is seen while the setting was never set.
 * "Show" switches it on, "Don't show" and closing the dialog switch it off; after that only Settings changes it.
 */
@Composable
fun DiscordStatusPrompt(controller: PresenceController) {
    val open by controller.prompt.collectAsState()
    if (!open) return
    AlertDialog(
        onDismissRequest = { controller.answerPrompt(false) },
        title = { Text(DiscordStatusLabels.PROMPT_TITLE) },
        text = { Text(DiscordStatusLabels.HINT) },
        confirmButton = {
            TextButton(onClick = { controller.answerPrompt(true) }, modifier = Modifier.testTag("discord.prompt.show")) { // not-ui: a test tag
                Text(DiscordStatusLabels.SHOW)
            }
        },
        dismissButton = {
            TextButton(onClick = { controller.answerPrompt(false) }, modifier = Modifier.testTag("discord.prompt.dontShow")) { // not-ui: a test tag
                Text(DiscordStatusLabels.DONT_SHOW)
            }
        },
        modifier = Modifier.testTag("discord.prompt"), // not-ui: a test tag
    )
}

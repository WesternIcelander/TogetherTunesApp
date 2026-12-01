package io.siggi.togethertunes.desktop.presence

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.presence.DiscordIpc
import io.siggi.togethertunes.shared.presence.IpcFrame
import io.siggi.togethertunes.shared.presence.PresenceActivity
import io.siggi.togethertunes.shared.presence.PresenceConnection
import io.siggi.togethertunes.shared.presence.PresenceController
import io.siggi.togethertunes.shared.presence.PresenceRules
import io.siggi.togethertunes.shared.presence.PresenceSetting
import io.siggi.togethertunes.shared.presence.PresenceTransport
import io.siggi.togethertunes.shared.viewmodel.DiscordStatusLabels
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.ui.settings.DiscordStatusSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class DiscordStatusTest {
    /** A Discord on slot 0 that accepts the handshake and answers every command. */
    private class FakeDiscord : PresenceTransport {
        val activities = CopyOnWriteArrayList<String>()

        override suspend fun open(slot: Int): PresenceConnection? = if (slot != 0) null else object : PresenceConnection {
            val inbox = Channel<ByteArray>(Channel.UNLIMITED)
            var buffer = ByteArray(0)

            override suspend fun write(bytes: ByteArray) {
                val (op, len) = DiscordIpc.header(bytes)
                val json = bytes.copyOfRange(8, 8 + len).decodeToString()
                val reply = if (op == DiscordIpc.OP_HANDSHAKE) {
                    """{"evt":"READY"}"""
                } else {
                    activities += json
                    """{"nonce":"${Regex("\"nonce\":\"([^\"]*)\"").find(json)!!.groupValues[1]}"}"""
                }
                inbox.trySend(DiscordIpc.encode(IpcFrame(DiscordIpc.OP_FRAME, reply)))
            }

            override suspend fun readFully(n: Int): ByteArray {
                while (buffer.size < n) buffer += inbox.receiveCatching().getOrNull() ?: throw IllegalStateException("closed")
                return buffer.copyOf(n).also { buffer = buffer.copyOfRange(n, buffer.size) }
            }

            override suspend fun alive() = true

            override fun close() {
                inbox.close()
            }
        }
    }

    private fun controller(scope: CoroutineScope, discord: PresenceTransport, store: MemoryKeyValueStore = MemoryKeyValueStore()) =
        DiscordStatus.start(scope, store, applicationId = "1576739349901606933", transport = discord)!!

    @Test
    fun withoutAnApplicationIdThereIsNoDiscordStatus() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        assertNull(DiscordStatus.start(scope, MemoryKeyValueStore(), applicationId = "", transport = FakeDiscord()))
        scope.cancel()
    }

    @Test
    fun noFrameMeansNoStatus() = runBlocking {
        assertEquals(listOf<PresenceActivity?>(null), DiscordStatus.activities(flowOf<FrameViewModel?>(null)).toList())
    }

    @Test
    fun theFirstTimeQuestionShowSwitchesItOn() = runComposeUiTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val discord = FakeDiscord()
        val store = MemoryKeyValueStore()
        val c = controller(scope, discord, store)
        c.show(PresenceActivity(PresenceRules.LISTENING, "Song", "Band", startMs = 1_000))
        setContent { MaterialTheme { DiscordStatusPrompt(c) } }
        waitUntil(timeoutMillis = 5_000) { c.prompt.value }
        onNodeWithText(DiscordStatusLabels.PROMPT_TITLE).assertExists()
        onNodeWithText(DiscordStatusLabels.HINT).assertExists()
        onNodeWithTag("discord.prompt.show").performClick()
        waitForIdle()
        onNodeWithTag("discord.prompt").assertDoesNotExist()
        assertEquals(PresenceSetting.ON, c.setting.value)
        assertEquals("on", store.get(PresenceController.SETTING_KEY))
        waitUntil(timeoutMillis = 5_000) { discord.activities.isNotEmpty() }
        c.close()
        scope.cancel()
    }

    @Test
    fun theFirstTimeQuestionDontShowSwitchesItOff() = runComposeUiTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val discord = FakeDiscord()
        val c = controller(scope, discord)
        setContent { MaterialTheme { DiscordStatusPrompt(c) } }
        waitUntil(timeoutMillis = 5_000) { c.prompt.value }
        onNodeWithTag("discord.prompt.dontShow").performClick()
        waitForIdle()
        onNodeWithTag("discord.prompt").assertDoesNotExist()
        assertEquals(PresenceSetting.OFF, c.setting.value)
        assertEquals(emptyList(), discord.activities.toList())
        c.close()
        scope.cancel()
    }

    @Test
    fun theSettingsSwitch() = runComposeUiTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val discord = FakeDiscord()
        val store = MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "off"))
        val c = controller(scope, discord, store)
        setContent { MaterialTheme { DiscordStatusSetting(c) } }
        onNodeWithText(DiscordStatusLabels.SETTING).assertExists()
        onNodeWithText(DiscordStatusLabels.HINT).assertExists()
        onNodeWithTag("settings.discord.switch").assertIsOff()
        onNodeWithTag("settings.discord.switch").performClick()
        waitForIdle()
        onNodeWithTag("settings.discord.switch").assertIsOn()
        assertEquals("on", store.get(PresenceController.SETTING_KEY))
        onNodeWithTag("settings.discord.switch").performClick()
        waitForIdle()
        onNodeWithTag("settings.discord.switch").assertIsOff()
        assertEquals("off", store.get(PresenceController.SETTING_KEY))
        c.close()
        scope.cancel()
    }
}

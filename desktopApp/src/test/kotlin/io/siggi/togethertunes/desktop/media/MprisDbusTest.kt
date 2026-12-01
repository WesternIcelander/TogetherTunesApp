package io.siggi.togethertunes.desktop.media

import io.siggi.togethertunes.shared.viewmodel.MediaSessionSync
import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlan
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The MPRIS player on a real session bus, as a client sees it (another connection): its properties and their types,
 * `PropertiesChanged`, and the buttons. Runs on Linux with a session bus at a `unix:path=` address (skipped
 * elsewhere); `tools/linux-mpris-check.sh` runs it in a Linux container with its own bus and `playerctl`.
 */
class MprisDbusTest {
    private val address: String? = System.getenv("DBUS_SESSION_BUS_ADDRESS")

    private fun playerctl(vararg args: String): String {
        val p = ProcessBuilder(listOf("playerctl", "--player=togethertunes") + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        assertTrue(p.waitFor(10, TimeUnit.SECONDS))
        return out
    }

    @Test
    fun aClientSeesThePlayerAndItsButtonsAct() {
        assumeTrue(System.getProperty("os.name").lowercase().startsWith("linux") && !address.isNullOrEmpty(), "no session bus")
        val acted = LinkedBlockingQueue<SessionAction>()
        val controls = assertNotNull(MprisMediaControls.start({ acted += it }, address))
        val client = DBusConnectionBuilder.forAddress(address!!).withShared(false).build()
        try {
            assertEquals(MprisMediaControls.BUS_NAME, controls.busName)
            val changes = LinkedBlockingQueue<Map<String, Variant<*>>>()
            client.addSigHandler(Properties.PropertiesChanged::class.java) { s ->
                if (s.interfaceName == MprisMediaControls.PLAYER) changes += s.propertiesChanged
            }
            val props = client.getRemoteObject(controls.busName, MprisMediaControls.OBJECT_PATH, Properties::class.java)
            val player = client.getRemoteObject(controls.busName, MprisMediaControls.OBJECT_PATH, MediaPlayer2Player::class.java)

            assertEquals("TogetherTunes", props.GetAll(MprisMediaControls.ROOT)["Identity"]!!.value)
            assertEquals("Stopped", props.Get<String>(MprisMediaControls.PLAYER, "PlaybackStatus"))
            // Nothing is offered while nothing shows: the buttons do nothing.
            player.PlayPause()
            player.Next()

            val sync = MediaSessionSync(controls)
            sync.apply(
                SessionPlan(
                    metadata = SessionMetadata("Song", "Artist", "Album", "https://tt.example/c.jpg"),
                    playbackState = SessionPlaybackState.PLAYING,
                    actions = listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT),
                    position = SessionPosition(durationMs = 200_000.0, positionMs = 5_000.0),
                    positionKey = "k",
                ),
            )
            val first = assertNotNull(changes.poll(5, TimeUnit.SECONDS), "PropertiesChanged")
            assertTrue("Metadata" in first)

            val all = props.GetAll(MprisMediaControls.PLAYER)
            assertEquals("Playing", all["PlaybackStatus"]!!.value)
            assertEquals(true, all["CanGoNext"]!!.value)
            assertEquals(false, all["CanSeek"]!!.value)
            @Suppress("UNCHECKED_CAST")
            val metadata = all["Metadata"]!!.value as Map<String, Variant<*>>
            assertEquals("Song", metadata["xesam:title"]!!.value)
            assertEquals(listOf("Artist"), metadata["xesam:artist"]!!.value)
            assertEquals(200_000_000L, metadata["mpris:length"]!!.value)
            assertEquals("https://tt.example/c.jpg", metadata["mpris:artUrl"]!!.value)
            assertTrue((all["Position"]!!.value as Long) >= 5_000_000L)

            player.PlayPause()
            assertEquals(SessionAction.PAUSE, acted.poll(5, TimeUnit.SECONDS))
            player.Next()
            assertEquals(SessionAction.NEXT, acted.poll(5, TimeUnit.SECONDS))

            // A real MPRIS client (GLib's D-Bus), where one is installed (the container of tools/linux-mpris-check.sh).
            if (System.getenv("MPRIS_PLAYERCTL") == "1") {
                assertEquals("Playing|Song|Artist|Album|https://tt.example/c.jpg|200000000", playerctl("metadata", "--format", "{{status}}|{{title}}|{{artist}}|{{album}}|{{mpris:artUrl}}|{{mpris:length}}"))
                assertEquals("togethertunes", playerctl("--list-all"))
                playerctl("play-pause")
                assertEquals(SessionAction.PAUSE, acted.poll(5, TimeUnit.SECONDS))
                playerctl("next")
                assertEquals(SessionAction.NEXT, acted.poll(5, TimeUnit.SECONDS))
                playerctl("previous")
                assertTrue(playerctl("position").toDouble() >= 5.0)
            }
            player.Previous()
            player.Seek(1_000_000L)

            // Muted without canSkip: Paused, Next off, Play unmutes.
            changes.clear()
            sync.apply(
                SessionPlan(
                    metadata = SessionMetadata("Song", "Artist", "Album", "https://tt.example/c.jpg"),
                    playbackState = SessionPlaybackState.PAUSED,
                    actions = listOf(SessionAction.PLAY, SessionAction.PAUSE),
                    position = SessionPosition(durationMs = 200_000.0, positionMs = 6_000.0),
                    positionKey = "k2",
                ),
            )
            val seen = mutableMapOf<String, Variant<*>>()
            while (seen.keys.containsAll(listOf("CanGoNext", "PlaybackStatus")).not()) {
                seen += assertNotNull(changes.poll(5, TimeUnit.SECONDS), "PropertiesChanged")
            }
            assertEquals(false, seen["CanGoNext"]!!.value)
            assertEquals("Paused", seen["PlaybackStatus"]!!.value)
            player.Next()
            player.PlayPause()
            assertEquals(SessionAction.PLAY, acted.poll(5, TimeUnit.SECONDS), "Next isn't offered, so only Play arrives")

            sync.apply(SessionPlan.EMPTY)
            assertEquals("Stopped", props.Get<String>(MprisMediaControls.PLAYER, "PlaybackStatus"))
            assertTrue(acted.isEmpty())
        } finally {
            client.disconnect()
            controls.close()
        }
    }
}

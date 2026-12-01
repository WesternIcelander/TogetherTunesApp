package io.siggi.togethertunes.desktop.media

import com.sun.jna.Pointer
import com.sun.jna.WString
import io.siggi.togethertunes.shared.viewmodel.MediaSessionSync
import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlan
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmtcMediaControlsTest {
    /** Records the helper's calls; the handle is a dummy pointer. */
    private class FakeLib(private val create: Boolean = true) : SmtcLibrary {
        val calls = mutableListOf<String>()
        var callback: SmtcLibrary.ButtonCallback? = null
        val handle = Pointer(42)

        override fun tt_smtc_create(hwnd: Pointer?, callback: SmtcLibrary.ButtonCallback): Pointer? {
            calls += "create"
            this.callback = callback
            return if (create) handle else null
        }

        override fun tt_smtc_set_metadata(handle: Pointer, title: WString?, artist: WString?, album: WString?, artworkUrl: WString?): Int {
            calls += "metadata $title|$artist|$album|$artworkUrl"
            return 0
        }

        override fun tt_smtc_set_state(handle: Pointer, state: Int, buttons: Int): Int {
            calls += "state $state $buttons"
            return 0
        }

        override fun tt_smtc_set_timeline(handle: Pointer, durationMs: Long, positionMs: Long): Int {
            calls += "timeline $durationMs $positionMs"
            return 0
        }

        override fun tt_smtc_destroy(handle: Pointer) {
            calls += "destroy"
        }
    }

    private val song = SessionMetadata("Song", "Artist", "Room", "https://tt.example/c.jpg")
    private val plan = SessionPlan(
        metadata = song,
        playbackState = SessionPlaybackState.PLAYING,
        actions = listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT),
        position = SessionPosition(durationMs = 180_000.0, positionMs = 12_345.6),
        positionKey = "k1",
    )

    @Test
    fun nothingIsCalledBeforeTheWindowThenEverythingSetSoFar() {
        val lib = FakeLib()
        val acted = mutableListOf<SessionAction>()
        val c = SmtcMediaControls(lib) { acted += it }
        MediaSessionSync(c).apply(plan)
        assertEquals(emptyList(), lib.calls)
        assertTrue(c.attach(Pointer(7)))
        assertEquals(
            listOf("create", "metadata Song|Artist|Room|https://tt.example/c.jpg", "state 1 7", "timeline 180000 12345"),
            lib.calls,
        )
        lib.callback!!.invoke(SmtcLibrary.BUTTON_NEXT)
        lib.callback!!.invoke(SmtcLibrary.BUTTON_PAUSE)
        lib.callback!!.invoke(99)
        assertEquals(listOf(SessionAction.NEXT, SessionAction.PAUSE), acted)
        c.close()
        assertEquals("destroy", lib.calls.last())
    }

    @Test
    fun mutedIsPausedWithoutNextAndClearedIsClosed() {
        val lib = FakeLib()
        val acted = mutableListOf<SessionAction>()
        val c = SmtcMediaControls(lib) { acted += it }
        c.attach(Pointer(7))
        val sync = MediaSessionSync(c)
        sync.apply(plan.copy(playbackState = SessionPlaybackState.PAUSED, actions = listOf(SessionAction.PLAY, SessionAction.PAUSE), position = null, positionKey = ""))
        assertTrue("state 2 3" in lib.calls)
        assertEquals("timeline -1 0", lib.calls.last())
        lib.callback!!.invoke(SmtcLibrary.BUTTON_NEXT)
        assertEquals(emptyList(), acted, "Next isn't offered")
        lib.calls.clear()
        sync.apply(SessionPlan.EMPTY)
        assertEquals(listOf("metadata null|null|null|null", "state 0 0"), lib.calls.take(2))
        lib.callback!!.invoke(SmtcLibrary.BUTTON_PLAY)
        assertEquals(emptyList(), acted, "nothing is offered while nothing shows")
    }

    @Test
    fun noControlsForTheWindow() {
        val lib = FakeLib(create = false)
        val c = SmtcMediaControls(lib) {}
        c.showMetadata(song)
        assertEquals(false, c.attach(null))
        assertEquals(listOf("create"), lib.calls)
        c.close()
        assertEquals(listOf("create"), lib.calls)
    }

    @Test
    fun theHelperIsLookedForExplicitlyThenInTheAppResourcesThenInItsBuildOutput() {
        val props = mapOf(
            "togethertunes.smtc" to "/x/tt_smtc.dll",
            "compose.application.resources.dir" to "/app/resources",
            "user.dir" to "/repo/desktopApp",
        )
        val c = SmtcLibrary.candidates(property = { props[it] }, env = { null })
        assertEquals(
            listOf(
                File("/x/tt_smtc.dll"),
                File("/app/resources/tt_smtc.dll"),
                File("/repo/desktopApp/native/windows-smtc/out/tt_smtc.dll"),
                File("/repo/desktopApp/desktopApp/native/windows-smtc/out/tt_smtc.dll"),
            ),
            c,
        )
    }
}

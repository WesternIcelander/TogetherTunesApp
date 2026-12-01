package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.webtraces.StepRunner
import io.siggi.togethertunes.shared.webtraces.WebTrace
import io.siggi.togethertunes.shared.webtraces.bool
import io.siggi.togethertunes.shared.webtraces.replay
import io.siggi.togethertunes.shared.webtraces.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * One window with sound per person: the web's `soundwindow` trace and `roomclient`'s `soundWindowId`
 * scenario replayed, soundwindow.test.mjs ported, and the app's window ids.
 */
class SoundWindowTest {
    // --- the traces ---------------------------------------------------------------------------------

    @Test
    fun everySoundwindowFunctionFollowsTheWeb() {
        val trace = WebTrace.load("soundwindow")
        val compared = trace.replay { _ -> StepRunner { step -> run(step) } }
        assertEquals(trace.scenarios.sumOf { it.steps.size }, compared)
    }

    private fun run(step: WebTrace.Step): JsonElement {
        val i = step.input
        fun holder() = SoundHolder.of(i.str("holder")!!)
        return when (step.op) {
            "constants" -> buildJsonObject {
                put("MOVE_PLAYER_TEXT", MOVE_PLAYER_TEXT)
                put("ENABLE_SOUND_TEXT", ENABLE_SOUND_TEXT)
                put("RESTORE_SOUND_TEXT", RESTORE_SOUND_TEXT)
            }
            "initialSoundHolder" -> JsonPrimitive(initialSoundHolder(i.str("windowId")).wire)
            "soundHolderOnIdentity" -> JsonPrimitive(soundHolderOnIdentity(holder(), i.bool("anonymous")!!).wire)
            "soundHolderOnMessage" -> JsonPrimitive(soundHolderOnMessage(i.bool("holder")!!).wire)
            "loadsMedia" -> JsonPrimitive(loadsMedia(holder()))
            "overlayPlan" -> {
                val p = overlayPlan(
                    OverlayInput(
                        holder = holder(),
                        hasEntry = i.bool("hasEntry")!!,
                        playing = i.bool("playing")!!,
                        locked = i.bool("locked")!!,
                        needsRestore = i.bool("needsRestore")!!,
                    ),
                )
                buildJsonObject {
                    put("shown", p.shown)
                    put("text", p.text)
                }
            }
            "overlayClickPlan" -> {
                val p = overlayClickPlan(holder(), i.bool("needsRestore")!!)
                buildJsonObject {
                    put("claim", p.claim)
                    put("then", p.then)
                }
            }
            else -> error("op ${step.op} isn't replayed")
        }
    }

    @Test
    fun windowIdsFollowTheWebsSoundWindowId() {
        val compared = WebTrace.load("roomclient").replay(scenarios = { it.name == "soundWindowId" }) {
            StepRunner { step ->
                val stored = step.input.str("stored")
                val store = MemoryKeyValueStore(if (stored != null) mapOf(WINDOW_ID_KEY to stored) else emptyMap())
                val id = WindowIds(store).forWindow()
                if (id == stored) {
                    JsonPrimitive(id)
                } else {
                    buildJsonObject {
                        put("generated", Regex("^[0-9a-f]{32}$").matches(id))
                        put("stored", store.get(WINDOW_ID_KEY) == id)
                    }
                }
            }
        }
        assertEquals(6, compared)
    }

    // --- soundwindow.test.mjs ------------------------------------------------------------------------

    @Test
    fun theHolderIsUnknownUntilTheSocketSaysAnonymousAndNoWindowIdAlwaysHere() {
        assertEquals(SoundHolder.UNKNOWN, initialSoundHolder("abcdefgh"))
        assertEquals(SoundHolder.HERE, initialSoundHolder(null))
        assertEquals(SoundHolder.HERE, soundHolderOnIdentity(SoundHolder.UNKNOWN, true))
        assertEquals(SoundHolder.HERE, soundHolderOnIdentity(SoundHolder.ELSEWHERE, true), "signed out: no sound messages any more")
        assertEquals(SoundHolder.UNKNOWN, soundHolderOnIdentity(SoundHolder.UNKNOWN, false))
        assertEquals(SoundHolder.ELSEWHERE, soundHolderOnIdentity(SoundHolder.ELSEWHERE, false))
        assertEquals(SoundHolder.HERE, soundHolderOnIdentity(SoundHolder.HERE, false))
        assertEquals(SoundHolder.HERE, soundHolderOnMessage(true))
        assertEquals(SoundHolder.ELSEWHERE, soundHolderOnMessage(false))
        assertTrue(loadsMedia(SoundHolder.HERE))
        assertFalse(loadsMedia(SoundHolder.ELSEWHERE))
        assertFalse(loadsMedia(SoundHolder.UNKNOWN))
    }

    private val base = OverlayInput(holder = SoundHolder.HERE, hasEntry = true, playing = true, locked = false, needsRestore = false)

    @Test
    fun theOverlaySaysMovePlayerHereWhileAnotherWindowPlays() {
        assertEquals(OverlayPlan(false, "Click to enable sound"), overlayPlan(base))
        assertEquals(OverlayPlan(true, "Click to enable sound"), overlayPlan(base.copy(locked = true)))
        assertFalse(overlayPlan(base.copy(locked = true, playing = false)).shown)
        assertEquals(OverlayPlan(true, "Tap to restore sound"), overlayPlan(base.copy(needsRestore = true)))
        assertEquals(OverlayPlan(true, "Move player here"), overlayPlan(base.copy(holder = SoundHolder.ELSEWHERE, playing = false)))
        assertEquals(
            OverlayPlan(true, "Move player here"),
            overlayPlan(base.copy(holder = SoundHolder.ELSEWHERE, locked = true, needsRestore = true)),
            "Move player here wins over the autoplay block",
        )
        assertFalse(overlayPlan(base.copy(holder = SoundHolder.ELSEWHERE, hasEntry = false)).shown, "nothing to move")
        assertFalse(overlayPlan(base.copy(holder = SoundHolder.UNKNOWN, locked = true)).shown)
        // The app has no autoplay block or Web Audio: only "Move player here" ever shows.
        assertFalse(overlayPlan(OverlayInput(SoundHolder.HERE, hasEntry = true, playing = true)).shown)
    }

    @Test
    fun theClickClaimsOnlyFromElsewhereThenRestoresOrUnlocks() {
        assertEquals(ClickPlan(true, "unlock"), overlayClickPlan(SoundHolder.ELSEWHERE, false))
        assertEquals(ClickPlan(true, "restore"), overlayClickPlan(SoundHolder.ELSEWHERE, true))
        assertEquals(ClickPlan(false, "unlock"), overlayClickPlan(SoundHolder.HERE, false))
        assertEquals(ClickPlan(false, "restore"), overlayClickPlan(SoundHolder.HERE, true))
    }

    // --- the app's own parts ------------------------------------------------------------------------

    @Test
    fun mediaLoadOnlyInListenModeWhileThisWindowHoldsTheSound() {
        assertTrue(loadsMedia(RoomMode.LISTEN, SoundHolder.HERE))
        assertFalse(loadsMedia(RoomMode.REMOTE, SoundHolder.HERE), "requests-only mode loads no media")
        for (h in listOf(SoundHolder.UNKNOWN, SoundHolder.ELSEWHERE)) {
            assertFalse(loadsMedia(RoomMode.LISTEN, h))
            assertFalse(loadsMedia(RoomMode.REMOTE, h))
        }
    }

    @Test
    fun eachWindowHasItsOwnIdKeptAcrossRestarts() {
        val store = MemoryKeyValueStore()
        val ids = WindowIds(store)
        val main = ids.forWindow()
        assertTrue(isValidWindowId(main))
        assertEquals(main, ids.forWindow(WindowIds.MAIN))
        val second = ids.forWindow("scene-2")
        assertNotEquals(main, second)
        assertEquals(main, store.get(WINDOW_ID_KEY))
        assertEquals(second, store.get("$WINDOW_ID_KEY.scene-2"))
        // A restart (a new instance on the same store) keeps them.
        val again = WindowIds(store)
        assertEquals(main, again.forWindow())
        assertEquals(second, again.forWindow("scene-2"))
        // Two installs differ.
        assertNotEquals(main, WindowIds(MemoryKeyValueStore()).forWindow())
    }

    @Test
    fun aFailingStoreStillGivesTheInstanceOneStableId() {
        val broken = object : KeyValueStore {
            override fun get(key: String): String? = throw IllegalStateException("blocked")
            override fun set(key: String, value: String?) = throw IllegalStateException("blocked")
        }
        val ids = WindowIds(broken)
        val id = ids.forWindow()
        assertTrue(isValidWindowId(id))
        assertEquals(id, ids.forWindow())
        val none = WindowIds(null)
        assertEquals(none.forWindow(), none.forWindow())
        assertFalse(isValidWindowId("short"))
        assertFalse(isValidWindowId("has space in it"))
        assertFalse(isValidWindowId("x".repeat(65)))
        assertTrue(isValidWindowId("abc_DEF-12"))
    }

    /** soundwindow.test.mjs's HolderMuteReport case. */
    @Test
    fun theHolderReportsItsMuteWhenItBecomesTheHolderAndOnEveryChange() {
        val r = HolderMuteReport()
        assertEquals(null, r.muted(true), "not the holder yet")
        assertEquals(null, r.sound(false, true), "another window holds it")
        assertEquals(false, r.sound(true, false), "became the holder: report at once")
        assertEquals(null, r.muted(false), "unchanged")
        assertEquals(true, r.muted(true))
        assertEquals(null, r.muted(true))
        assertEquals(true, r.sound(true, true), "a fresh sound {holder: true} (a reconnect) reports again")
        assertEquals(null, r.sound(false, true), "released")
        assertEquals(null, r.muted(false), "not reported while another window holds it")
        assertEquals(false, r.sound(true, false), "claimed back")
    }
}

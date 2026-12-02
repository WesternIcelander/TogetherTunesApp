package io.siggi.togethertunes.shared.presence

import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresenceControllerTest {
    private val appId = "1576739349901606933"

    private fun song(title: String = "Song", start: Long = 1_000_000, listeners: Int? = null) =
        PresenceActivity(
            type = PresenceRules.LISTENING, details = title, state = "Band", startMs = start, endMs = start + 200_000,
            party = listeners?.let { PresenceParty("p".repeat(64), it) },
        )

    /** A fake Discord on one of the sockets: answers the handshake, records every SET_ACTIVITY with its time. */
    private class FakeDiscord(val test: TestScope, var slot: Int = 3) : PresenceTransport {
        var running = true
        var refuseHandshake = false

        /** Answers a status with a `party` with an error, as Discord does for one it won't take. */
        var refuseParty = false
        val opened = mutableListOf<Int>()
        val activities = mutableListOf<Pair<Long, JsonObject?>>()
        val pongs = mutableListOf<String>()
        var connections = 0
        var current: Conn? = null

        override suspend fun open(slot: Int): PresenceConnection? {
            opened += slot
            if (!running || slot != this.slot) return null
            connections++
            return Conn().also { current = it }
        }

        /** Discord quits: the connection breaks. */
        fun quit() {
            running = false
            current?.dead = true
            current?.inbox?.close()
        }

        inner class Conn : PresenceConnection {
            val inbox = Channel<ByteArray>(Channel.UNLIMITED)
            private var buffer = ByteArray(0)
            var dead = false
            var closed = false

            fun send(frame: IpcFrame) {
                inbox.trySend(DiscordIpc.encode(frame))
            }

            override suspend fun write(bytes: ByteArray) {
                if (dead) throw IllegalStateException("broken pipe")
                var at = 0
                while (at < bytes.size) {
                    val (op, len) = DiscordIpc.header(bytes.copyOfRange(at, at + 8))
                    val json = bytes.copyOfRange(at + 8, at + 8 + len).decodeToString()
                    at += 8 + len
                    val p = DiscordIpc.payload(IpcFrame(op, json))
                    when (op) {
                        DiscordIpc.OP_HANDSHAKE -> {
                            if (refuseHandshake) {
                                send(IpcFrame(DiscordIpc.OP_CLOSE, """{"code":4000,"message":"Invalid Client ID"}"""))
                            } else {
                                send(IpcFrame(DiscordIpc.OP_FRAME, """{"cmd":"DISPATCH","evt":"READY","data":{"v":1}}"""))
                            }
                        }
                        DiscordIpc.OP_FRAME -> {
                            val args = p!!["args"]!!.jsonObject
                            val activity = args["activity"]
                            activities += test.testScheduler.currentTime to (if (activity is JsonNull) null else activity!!.jsonObject)
                            val nonce = p["nonce"]!!.jsonPrimitive.content
                            if (refuseParty && activity is JsonObject && activity["party"] != null) {
                                send(IpcFrame(DiscordIpc.OP_FRAME, buildJsonObject {
                                    put("cmd", "SET_ACTIVITY"); put("evt", "ERROR"); put("nonce", nonce)
                                    put("data", buildJsonObject { put("code", 4000); put("message", "child \"party\" fails") })
                                }.toString()))
                            } else {
                                send(IpcFrame(DiscordIpc.OP_FRAME, buildJsonObject { put("cmd", "SET_ACTIVITY"); put("nonce", nonce) }.toString()))
                            }
                        }
                        DiscordIpc.OP_PONG -> pongs += json
                    }
                }
            }

            override suspend fun readFully(n: Int): ByteArray {
                while (buffer.size < n) {
                    val chunk = inbox.receiveCatching().getOrNull() ?: throw IllegalStateException("closed")
                    buffer += chunk
                }
                return buffer.copyOf(n).also { buffer = buffer.copyOfRange(n, buffer.size) }
            }

            override suspend fun alive(): Boolean = !dead && !closed

            override fun close() {
                closed = true
                inbox.close()
            }
        }
    }

    private class Env(val test: TestScope, store: MemoryKeyValueStore = MemoryKeyValueStore()) {
        val discord = FakeDiscord(test)
        val scope = CoroutineScope(StandardTestDispatcher(test.testScheduler))
        val store = store
        val logs = mutableListOf<String>()
        val controller = PresenceController(appId(), discord, store, scope, pid = 4242, nowMs = { test.testScheduler.currentTime }, log = { logs += it })

        companion object {
            fun appId() = "1576739349901606933"
        }
    }

    private fun sizes(d: FakeDiscord) =
        d.activities.map { a -> a.second?.get("party")?.jsonObject?.get("size")?.jsonArray?.map { it.jsonPrimitive.content.toInt() } }

    private fun titles(d: FakeDiscord) = d.activities.map { it.second?.get("details")?.jsonPrimitive?.content }

    @Test
    fun theFirstTimeDiscordIsSeenItAsksOnceAndShowSwitchesItOn() = runTest {
        val env = Env(this)
        val c = env.controller
        assertEquals(PresenceSetting.UNSET, c.setting.value)
        c.show(song())
        c.start()
        runCurrent()
        // Slots 0 … 3 tried; the handshake on 3 is accepted.
        assertEquals(listOf(0, 1, 2, 3), env.discord.opened)
        assertTrue(c.connected.value)
        assertTrue(c.prompt.value)
        assertTrue(env.discord.activities.isEmpty(), "nothing shown before the answer")
        c.answerPrompt(true)
        runCurrent()
        assertFalse(c.prompt.value)
        assertEquals(PresenceSetting.ON, c.setting.value)
        assertEquals("on", env.store.get(PresenceController.SETTING_KEY))
        assertEquals(listOf<String?>("Song"), titles(env.discord))
        val sent = env.discord.activities[0].second!!
        assertEquals(2, sent["type"]!!.jsonPrimitive.content.toInt())
        env.scope.cancel()
    }

    @Test
    fun dontShowOrClosingTheQuestionSwitchesItOffAndDisconnects() = runTest {
        val env = Env(this)
        val c = env.controller
        c.show(song())
        c.start()
        runCurrent()
        assertTrue(c.prompt.value)
        c.answerPrompt(false)
        runCurrent()
        assertEquals(PresenceSetting.OFF, c.setting.value)
        assertEquals("off", env.store.get(PresenceController.SETTING_KEY))
        assertFalse(c.connected.value)
        assertTrue(env.discord.activities.isEmpty())
        // Off: nothing is looked for any more, and the question never comes back.
        val opened = env.discord.opened.size
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(opened, env.discord.opened.size)
        assertFalse(c.prompt.value)
        env.scope.cancel()
    }

    @Test
    fun aSetSettingIsNeverAskedAgain() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val c = env.controller
        c.show(song())
        c.start()
        runCurrent()
        assertFalse(c.prompt.value)
        assertEquals(listOf<String?>("Song"), titles(env.discord))
        env.scope.cancel()
    }

    @Test
    fun atMostOneUpdateEveryFourSecondsTheLatestWinning() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val c = env.controller
        c.show(song("A"))
        c.start()
        runCurrent()
        assertEquals(listOf(0L), env.discord.activities.map { it.first })
        advanceTimeBy(1_000)
        c.show(song("B"))
        runCurrent()
        advanceTimeBy(1_000)
        c.show(song("C"))
        runCurrent()
        assertEquals(1, env.discord.activities.size, "throttled")
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(listOf<String?>("A", "C"), titles(env.discord))
        assertEquals(4_000L, env.discord.activities[1].first)
        // A small move of the progress bar isn't sent; a seek is.
        advanceTimeBy(10_000)
        c.show(song("C", start = 1_001_000))
        runCurrent()
        assertEquals(2, env.discord.activities.size)
        c.show(song("C", start = 1_030_000))
        runCurrent()
        assertEquals(3, env.discord.activities.size)
        // Cleared (paused): activity null.
        advanceTimeBy(5_000)
        c.show(null)
        runCurrent()
        assertNull(env.discord.activities.last().second)
        env.scope.cancel()
    }

    @Test
    fun switchingOffClearsTheStatusAndOnShowsItAgain() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val c = env.controller
        c.show(song())
        c.start()
        runCurrent()
        advanceTimeBy(5_000)
        c.setEnabled(false)
        runCurrent()
        assertEquals(listOf<String?>("Song", null), titles(env.discord))
        assertFalse(c.connected.value)
        assertTrue(env.discord.current!!.closed)
        c.setEnabled(true)
        runCurrent()
        assertTrue(c.connected.value)
        assertEquals(listOf<String?>("Song", null, "Song"), titles(env.discord))
        assertFalse(c.prompt.value)
        env.scope.cancel()
    }

    @Test
    fun withoutDiscordItTriesEveryFifteenSecondsAndReconnectsAfterARestart() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val d = env.discord
        d.running = false
        val c = env.controller
        c.show(song())
        c.start()
        runCurrent()
        assertEquals(10, d.opened.size, "every slot tried once")
        advanceTimeBy(14_000)
        runCurrent()
        assertEquals(10, d.opened.size)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(20, d.opened.size)
        // Discord starts: found on the next try, and shown.
        d.running = true
        advanceTimeBy(15_000)
        runCurrent()
        assertTrue(c.connected.value)
        assertEquals(1, d.activities.size)
        // Discord quits while nothing changes: noticed on the next check, then looked for again.
        d.quit()
        advanceTimeBy(15_001)
        runCurrent()
        assertFalse(c.connected.value)
        d.running = true
        advanceTimeBy(15_001)
        runCurrent()
        assertTrue(c.connected.value)
        assertEquals(2, d.connections)
        assertEquals(listOf<String?>("Song", "Song"), titles(d), "shown again after the restart")
        env.scope.cancel()
    }

    @Test
    fun aRefusedHandshakeCountsAsNotRunningAndPingsAreAnswered() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val d = env.discord
        d.refuseHandshake = true
        val c = env.controller
        c.start()
        runCurrent()
        assertFalse(c.connected.value)
        assertTrue(d.current!!.closed)
        d.refuseHandshake = false
        advanceTimeBy(15_001)
        runCurrent()
        assertTrue(c.connected.value)
        // A ping on the way to a reply is answered with the same payload.
        advanceTimeBy(5_000)
        d.current!!.send(IpcFrame(DiscordIpc.OP_PING, """{"n":1}"""))
        c.show(song())
        runCurrent()
        assertEquals(listOf("""{"n":1}"""), d.pongs)
        assertEquals(1, d.activities.size)
        env.scope.cancel()
    }

    @Test
    fun closeDisconnects() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val c = env.controller
        c.show(song())
        c.start()
        runCurrent()
        c.close()
        runCurrent()
        assertFalse(c.connected.value)
        assertTrue(env.discord.current!!.closed)
        env.scope.cancel()
    }

    @Test
    fun aChangedListenerCountIsSentThroughTheThrottledUpdates() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val c = env.controller
        c.show(song(listeners = 2))
        c.start()
        runCurrent()
        assertEquals(listOf(listOf(2, 0)), sizes(env.discord))
        // Someone joins 1 s later: sent once the 4 s are over, not before.
        advanceTimeBy(1_000)
        c.show(song(listeners = 3))
        runCurrent()
        assertEquals(1, env.discord.activities.size)
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(listOf(listOf(2, 0), listOf(3, 0)), sizes(env.discord))
        assertEquals(4_000L, env.discord.activities[1].first)
        // Everyone else leaves: the status without a party.
        advanceTimeBy(5_000)
        c.show(song())
        runCurrent()
        assertEquals(listOf(listOf(2, 0), listOf(3, 0), null), sizes(env.discord))
        env.scope.cancel()
    }

    @Test
    fun aRefusedPartyIsResentWithoutItAndLeftOutUntilARestart() = runTest {
        val env = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        val d = env.discord
        d.refuseParty = true
        val c = env.controller
        c.show(song("A", listeners = 3))
        c.start()
        runCurrent()
        // The refused one, then the same status without the party at once.
        assertEquals(listOf<String?>("A", "A"), titles(d))
        assertEquals(listOf(listOf(3, 0), null), sizes(d))
        assertTrue(c.partyRefused)
        assertTrue(env.logs.any { it.contains("without") }, env.logs.toString())
        assertEquals("A", c.lastSent!!.details)
        assertNull(c.lastSent!!.party)
        // Later statuses (a new song, a new count) leave it out, also after Discord restarts.
        advanceTimeBy(5_000)
        c.show(song("B", listeners = 4))
        runCurrent()
        assertEquals(listOf(listOf(3, 0), null, null), sizes(d))
        // Only the count changing isn't a change any more.
        advanceTimeBy(5_000)
        c.show(song("B", listeners = 5))
        runCurrent()
        assertEquals(3, d.activities.size)
        d.quit()
        advanceTimeBy(15_001)
        runCurrent()
        d.running = true
        d.refuseParty = false
        advanceTimeBy(15_001)
        runCurrent()
        assertTrue(c.connected.value)
        assertEquals(listOf<String?>("A", "A", "B", "B"), titles(d))
        assertNull(sizes(d).last())
        // A new controller (the app restarted) tries the party again.
        val again = Env(this, MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on")))
        again.controller.show(song("C", listeners = 2))
        again.controller.start()
        runCurrent()
        assertEquals(listOf(listOf(2, 0)), sizes(again.discord))
        assertFalse(again.controller.partyRefused)
        env.scope.cancel()
        again.scope.cancel()
    }
}

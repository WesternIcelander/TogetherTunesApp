package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.alone.AutoplayPicker.Pick
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [AutoplayPicker], ported with the server's `AutoplayPickerTest` (`../src/test/java/…/rooms/`): the
 * weight ramp, the distribution in one pool and with recently played songs, taking turns, and empty or
 * used-up pools. (Kotlin's seeded [Random] isn't `java.util.Random`, so the distributions are checked,
 * not the server's exact picks.)
 */
class AutoplayPickerTest {
    private fun pool(vararg people: AutoplayPicker.Person) = AutoplayPicker.Pool(people.toList())
    private fun person(user: String, vararg items: String) = AutoplayPicker.Person(user, items.toList())
    private fun assertNear(expected: Double, actual: Double, delta: Double, message: String? = null) =
        assertTrue(kotlin.math.abs(expected - actual) <= delta, "${message ?: ""} expected $expected ± $delta, was $actual")

    @Test
    fun theRampIsLinearFromZeroToFull() {
        // pool of 40 at 50 %: back to full after 20 songs
        val x = AutoplayPicker.rampLength(50, 40)
        assertNear(20.0, x, 1e-9)
        assertNear(0.0, AutoplayPicker.weight(0, x), 1e-9, "weight 0 right after it played")
        assertNear(0.05, AutoplayPicker.weight(1, x), 1e-9)
        assertNear(0.5, AutoplayPicker.weight(10, x), 1e-9)
        assertNear(1.0, AutoplayPicker.weight(20, x), 1e-9)
        assertNear(1.0, AutoplayPicker.weight(500, x), 1e-9)
        assertNear(1.0, AutoplayPicker.weight(null, x), 1e-9, "never played here: full weight")
        assertNear(1.0, AutoplayPicker.weight(0, AutoplayPicker.rampLength(0, 40)), 1e-9, "recentPct 0: no ramp")
        assertNear(0.5, AutoplayPicker.weight(1, AutoplayPicker.rampLength(100, 2)), 1e-9)
    }

    @Test
    fun oneSongAtATimeIsUniformWithoutHistory() {
        val p = pool(person("alice", "a", "b"), person("bob", "c", "d"))
        val random = Random(1)
        val counts = HashMap<String, Int>()
        val n = 40_000
        repeat(n) {
            val picks = AutoplayPicker.pick(p, emptyMap(), emptySet(), 1, false, 50, null, random)
            assertEquals(1, picks.size)
            counts[picks[0].itemId] = (counts[picks[0].itemId] ?: 0) + 1
        }
        for (item in listOf("a", "b", "c", "d")) assertNear(0.25, (counts[item] ?: 0) / n.toDouble(), 0.015, item)
    }

    @Test
    fun recentlyPlayedSongsAreWeightedByTheRamp() {
        // pool of 4 at 100 %: X = 4. a just played (0), b two songs ago (0.5), c and d full (1).
        val p = pool(person("alice", "a", "b", "c", "d"))
        val ages = mapOf("a" to 0, "b" to 2, "d" to 7)
        val random = Random(2)
        val counts = HashMap<String, Int>()
        val n = 35_000
        repeat(n) {
            val id = AutoplayPicker.pick(p, ages, emptySet(), 1, false, 100, null, random)[0].itemId
            counts[id] = (counts[id] ?: 0) + 1
        }
        assertEquals(0, counts["a"] ?: 0, "weight 0 right after it played")
        assertNear(0.5 / 2.5, counts.getValue("b") / n.toDouble(), 0.015)
        assertNear(1 / 2.5, counts.getValue("c") / n.toDouble(), 0.015)
        assertNear(1 / 2.5, counts.getValue("d") / n.toDouble(), 0.015)
    }

    @Test
    fun aFullSectionUsesEverySongOnceAndNeverAWaitingOne() {
        val p = pool(person("alice", "a", "b", "c", "d", "e"))
        val picks = AutoplayPicker.pick(p, emptyMap(), setOf("c"), 10, false, 50, null, Random(3))
        assertEquals(4, picks.size, "only the songs that aren't waiting")
        assertEquals(setOf("a", "b", "d", "e"), picks.map { it.itemId }.toSet())
    }

    @Test
    fun whenEverySongJustPlayedOneIsPickedAnyway() {
        val p = pool(person("alice", "a"))
        assertEquals(listOf(Pick("a", "alice")), AutoplayPicker.pick(p, mapOf("a" to 0), emptySet(), 1, false, 50, null, Random(4)),
            "a one-song pool repeats")
    }

    @Test
    fun emptyPoolsPickNothing() {
        assertEquals(emptyList(), AutoplayPicker.pick(pool(), emptyMap(), emptySet(), 5, false, 50, null, Random(5)))
        assertEquals(emptyList(), AutoplayPicker.pick(pool(person("alice")), emptyMap(), emptySet(), 5, true, 50, null, Random(5)))
        assertEquals(emptyList(), AutoplayPicker.pick(pool(person("alice", "a")), emptyMap(), setOf("a"), 5, true, 50, null, Random(5)),
            "everything is waiting already")
        assertEquals(emptyList(), AutoplayPicker.pick(pool(person("alice", "a")), emptyMap(), emptySet(), 0, false, 50, null, Random(5)))
    }

    @Test
    fun oneSongSelectedByTwoPeopleIsAddedForTheFirstOfThem() {
        val p = pool(person("alice", "a"), person("bob", "a"))
        assertEquals(listOf(Pick("a", "alice")), AutoplayPicker.pick(p, emptyMap(), emptySet(), 3, false, 50, null, Random(6)))
    }

    @Test
    fun peopleTakeTurns() {
        val p = pool(person("alice", "a1", "a2", "a3", "a4"), person("bob", "b1", "b2"), person("carol", "c1", "c2", "c3"))
        val users = AutoplayPicker.pick(p, emptyMap(), emptySet(), 9, true, 50, null, Random(7)).map { it.userId }
        assertEquals(listOf("alice", "bob", "carol", "alice", "bob", "carol", "alice", "carol", "alice"), users,
            "round and round; someone with no songs left is passed over")
        val after = AutoplayPicker.pick(p, emptyMap(), emptySet(), 3, true, 50, "bob", Random(7)).map { it.userId }
        assertEquals(listOf("carol", "alice", "bob"), after, "the turn after the last one")
        val gone = AutoplayPicker.pick(p, emptyMap(), emptySet(), 2, true, 50, "dave", Random(7)).map { it.userId }
        assertEquals(listOf("alice", "bob"), gone, "the last one isn't selecting any more: from the first")
        val skipped = AutoplayPicker.pick(p, emptyMap(), setOf("b1", "b2"), 3, true, 50, "alice", Random(7)).map { it.userId }
        assertEquals(listOf("carol", "alice", "carol"), skipped, "bob's songs are all waiting already")
    }

    @Test
    fun inTurnsTheRampUsesThatPersonsPool() {
        // bob has 2 songs at 100 %: X = 2, so b1 one song ago has weight 0.5 and b2 full weight
        val p = pool(person("alice", "a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8"), person("bob", "b1", "b2"))
        val random = Random(8)
        var b1 = 0
        val n = 30_000
        repeat(n) {
            val pick = AutoplayPicker.pick(p, mapOf("b1" to 1), emptySet(), 1, true, 100, "alice", random)[0]
            assertEquals("bob", pick.userId)
            if (pick.itemId == "b1") b1++
        }
        assertNear(0.5 / 1.5, b1 / n.toDouble(), 0.015)
    }

    @Test
    fun theSameSeedPicksTheSameSongs() {
        val p = pool(person("alice", "a", "b", "c", "d", "e", "f"), person("bob", "g", "h"))
        val ages = mapOf("a" to 0, "c" to 1)
        val one = AutoplayPicker.pick(p, ages, emptySet(), 5, false, 50, null, Random(9))
        val two = AutoplayPicker.pick(p, ages, emptySet(), 5, false, 50, null, Random(9))
        assertEquals(one, two)
        assertTrue(one.none { it.itemId == "a" }, "weight 0 while others have some")
    }
}

package io.siggi.togethertunes.shared.alone

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Picks the songs autoplay adds, ported from the server's `rooms/AutoplayPicker` (`rooms.md#autoplay`)
 * with the same rules, so the app's local alone autoplay draws like a room: always shuffled, from one
 * pool (`random`) or taking turns between people (`turns`; the app's local mode has one person, the
 * port keeps both), each song weighted by how recently it played.
 *
 * **Recently played songs.** A song's *age* is how many songs started playing since it last started
 * (0: the one that started most recently, usually the one playing now; none: never played, or longer
 * ago than the history kept). With `X = recentPct / 100 × N`, `N` the number of different songs in the
 * pool being picked from, the weight is `min(1, age / X)`, and 1 without an age or with `X = 0`
 * (`recentPct` 0 switches the ramp off). A song is picked with probability weight / total weight; when
 * every candidate has weight 0 (a one-song pool that just played) one is picked uniformly, so a small
 * pool repeats instead of stopping.
 *
 * **Candidates.** Songs already waiting in the queue ([pick]'s `excluded`) and songs picked earlier in
 * the same call are never candidates.
 *
 * **Turns.** People take turns in their order in the [Pool]; the first turn goes to the person after
 * `lastTurnUserId`, or to the first person. A person with no candidate left is passed over.
 */
object AutoplayPicker {
    /** One person who selected playlists, with the different songs (item ids) in them. */
    class Person(val userId: String, itemIds: Collection<String>) {
        /** Sorted: a stable order for a seeded random. */
        val itemIds: List<String> = itemIds.toSet().sorted()

        override fun equals(other: Any?): Boolean = other is Person && userId == other.userId && itemIds == other.itemIds
        override fun hashCode(): Int = userId.hashCode() * 31 + itemIds.hashCode()
        override fun toString(): String = "Person($userId, ${itemIds.size} songs)"
    }

    /** Everyone's selected songs; people in turn order. */
    data class Pool(val people: List<Person>) {
        val isEmpty: Boolean get() = people.all { it.itemIds.isEmpty() }

        /** The different songs of everyone, each with the first person (in turn order) who selected it. */
        fun union(): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (p in people) for (item in p.itemIds) if (item !in out) out[item] = p.userId
            return out
        }

        /** The largest pool picked from in `turns` or `random` mode (how much history the weights need). */
        fun largest(turns: Boolean): Int = if (!turns) union().size else people.maxOfOrNull { it.itemIds.size } ?: 0
    }

    /** A picked song and the person it is added for (whose playlist it came from). */
    data class Pick(val itemId: String, val userId: String)

    /** The ramp's length: [recentPct] % of a pool of [poolSize] songs. */
    fun rampLength(recentPct: Int, poolSize: Int): Double = recentPct / 100.0 * poolSize

    /** A song's weight: `min(1, age / x)`; 1 with no age (null) or `x <= 0`. */
    fun weight(age: Int?, x: Double): Double {
        if (age == null || x <= 0) return 1.0
        return min(1.0, max(0, age) / x)
    }

    /**
     * Picks up to [count] songs.
     *
     * @param ages item id → age (see the class comment); items missing have none
     * @param excluded items never to pick (already waiting in the queue)
     * @param turns take turns between the people instead of one pool
     * @param lastTurnUserId the person autoplay added an entry for last, or null
     * @return the picks in order; fewer than [count] when the candidates ran out
     */
    fun pick(
        pool: Pool,
        ages: Map<String, Int>,
        excluded: Set<String>,
        count: Int,
        turns: Boolean,
        recentPct: Int,
        lastTurnUserId: String?,
        random: Random,
    ): List<Pick> {
        val out = ArrayList<Pick>()
        val taken = HashSet(excluded)
        if (count <= 0 || pool.isEmpty) return out
        if (!turns) {
            val union = pool.union()
            val x = rampLength(recentPct, union.size)
            while (out.size < count) {
                val candidates = union.keys.filter { it !in taken }
                if (candidates.isEmpty()) break
                val item = weighted(candidates, ages, x, random)
                taken += item
                out += Pick(item, union.getValue(item))
            }
            return out
        }
        val people = pool.people
        var next = 0
        for (i in people.indices) {
            if (people[i].userId == lastTurnUserId) {
                next = (i + 1) % people.size
                break
            }
        }
        while (out.size < count) {
            var found = false
            var k = 0
            while (k < people.size && !found) {
                val index = (next + k) % people.size
                val p = people[index]
                k++
                val candidates = p.itemIds.filter { it !in taken }
                if (candidates.isEmpty()) continue
                val item = weighted(candidates, ages, rampLength(recentPct, p.itemIds.size), random)
                taken += item
                out += Pick(item, p.userId)
                next = (index + 1) % people.size
                found = true
            }
            if (!found) break
        }
        return out
    }

    /** One of [candidates] (not empty), by weight; uniformly when every weight is 0. */
    private fun weighted(candidates: List<String>, ages: Map<String, Int>, x: Double, random: Random): String {
        val weights = DoubleArray(candidates.size) { weight(ages[candidates[it]], x) }
        val total = weights.sum()
        if (total <= 0) return candidates[random.nextInt(candidates.size)]
        var r = random.nextDouble() * total
        for (i in weights.indices) {
            r -= weights[i]
            if (r < 0 && weights[i] > 0) return candidates[i]
        }
        // rounding: the last candidate with any weight
        for (i in weights.indices.reversed()) if (weights[i] > 0) return candidates[i]
        return candidates.last()
    }
}

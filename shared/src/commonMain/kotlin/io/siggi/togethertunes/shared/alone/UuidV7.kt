package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.auth.secureRandomBytes
import io.siggi.togethertunes.shared.time.wallClockMs

/**
 * UUIDv7 ids (RFC 9562), as the server makes them (`db/UuidV7`): 48 bits of epoch milliseconds, the
 * version 7, 74 random bits with the RFC variant. The app gives its own records (a reported play, a
 * local queue entry) such ids, so the server can tell a resent play from a new one
 * (`POST /api/me/plays`). Ids made in the same millisecond still sort in the order they were made
 * (the random part is counted up), like the server's.
 *
 * Not thread-safe: one generator per thread, or calls from one thread (the alone session's).
 */
class UuidV7Generator(
    private val nowMs: () -> Long = { wallClockMs().toLong() },
    private val randomBytes: (Int) -> ByteArray = ::secureRandomBytes,
) {
    private var lastMs = -1L
    private var lastRand = ByteArray(10)

    /** The next id, as its canonical lowercase string. */
    fun next(): String {
        var ms = nowMs().coerceIn(0L, MAX_TIMESTAMP)
        val rand: ByteArray
        if (ms > lastMs) {
            rand = randomBytes(10).copyOf(10)
        } else {
            // Same (or an earlier) millisecond: count the last random part up, so the ids keep their order.
            ms = lastMs
            rand = lastRand.copyOf()
            if (!increment(rand)) {
                ms = (lastMs + 1).coerceAtMost(MAX_TIMESTAMP)
                randomBytes(10).copyInto(rand)
            }
        }
        lastMs = ms
        lastRand = rand
        return format(ms, rand)
    }

    /** Adds 1 to the 74 random bits (12 in [r]'s first two bytes, 62 in the rest); false on overflow. */
    private fun increment(r: ByteArray): Boolean {
        // byte 0 low nibble + byte 1: rand_a (12 bits); byte 2 low 6 bits .. byte 9: rand_b (62 bits)
        for (i in 9 downTo 0) {
            val mask = when (i) {
                0 -> 0x0F
                2 -> 0x3F
                else -> 0xFF
            }
            val v = (r[i].toInt() and mask) + 1
            if (v <= mask) {
                r[i] = ((r[i].toInt() and mask.inv()) or v).toByte()
                return true
            }
            r[i] = (r[i].toInt() and mask.inv()).toByte()
        }
        return false
    }

    companion object {
        private const val MAX_TIMESTAMP = (1L shl 48) - 1
        private const val HEX = "0123456789abcdef"

        private fun format(ms: Long, rand: ByteArray): String {
            val b = ByteArray(16)
            for (i in 0 until 6) b[i] = (ms ushr (40 - 8 * i)).toByte()
            b[6] = (0x70 or (rand[0].toInt() and 0x0F)).toByte()
            b[7] = rand[1]
            b[8] = (0x80 or (rand[2].toInt() and 0x3F)).toByte()
            for (i in 3 until 10) b[i + 6] = rand[i]
            val sb = StringBuilder(36)
            for (i in 0 until 16) {
                if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-')
                val v = b[i].toInt() and 0xFF
                sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
            }
            return sb.toString()
        }

        /**
         * Whether [id] is a canonical UUIDv7 string (the server's `UuidV7.isValid`): 36 characters,
         * lowercase hex, hyphens in the usual places, version 7, RFC variant.
         */
        fun isValid(id: String?): Boolean {
            if (id == null || id.length != 36) return false
            for (i in 0 until 36) {
                val c = id[i]
                if (i == 8 || i == 13 || i == 18 || i == 23) {
                    if (c != '-') return false
                } else if (!(c in '0'..'9' || c in 'a'..'f')) {
                    return false
                }
            }
            return id[14] == '7' && id[19] in "89ab"
        }

        /** The creation time (epoch ms) in a valid UUIDv7 [id]. */
        fun timestampMs(id: String): Long {
            require(isValid(id)) { "Not a canonical UUIDv7" }
            return (id.substring(0, 8) + id.substring(9, 13)).toLong(16)
        }
    }
}

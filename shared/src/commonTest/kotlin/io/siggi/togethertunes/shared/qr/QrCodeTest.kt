package io.siggi.togethertunes.shared.qr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QrCodeTest {
    private fun hash(qr: QrCode): String {
        var h = 0xcbf29ce484222325uL
        for (y in 0 until qr.size) for (x in 0 until qr.size) {
            h = h xor (if (qr.isDark(x, y)) 1uL else 0uL)
            h *= 0x100000001b3uL
        }
        return h.toString(16).padStart(16, '0')
    }

    @Test
    fun matchesZxingForEveryVersionAndLevel() {
        val lines = ZXING_VECTORS.lines().filter { it.isNotBlank() }
        assertEquals(160, lines.size)
        for (line in lines) {
            val (level, v, len, forced, hashForced, autoMask, hashAuto) = line.split(',')
            val ecc = QrCode.Ecc.valueOf(level)
            val text = vectorText(len.toInt(), v.toInt(), ecc.ordinal)
            val withMask = assertNotNull(QrCode.encode(text, ecc, mask = forced.toInt()))
            assertEquals(v.toInt(), withMask.version, line)
            assertEquals(hashForced, hash(withMask), "forced mask: $line")
            val auto = assertNotNull(QrCode.encode(text, ecc))
            assertEquals(v.toInt(), auto.version, line)
            assertEquals(autoMask.toInt(), auto.mask, "mask choice: $line")
            assertEquals(hashAuto, hash(auto), "auto: $line")
        }
    }

    @Test
    fun linkLikeTheServerDraws() {
        val qr = assertNotNull(QrCode.encode("https://tunes.example/link?code=BCDF-GHJK"))
        assertEquals(3, qr.version)
        assertEquals(2, qr.mask)
        assertEquals(29, qr.size)
        assertEquals(ZXING_LINK_ROWS, qr.rows())
    }

    @Test
    fun smallestVersionThatFits() {
        // Version 1-M holds 14 bytes, version 2-M 26.
        assertEquals(1, QrCode.encode("a".repeat(14))!!.version)
        assertEquals(2, QrCode.encode("a".repeat(15))!!.version)
        assertEquals(2, QrCode.encode("a".repeat(26))!!.version)
        assertEquals(3, QrCode.encode("a".repeat(27))!!.version)
        assertEquals(5, QrCode.encode("a", minVersion = 5)!!.version)
        assertEquals(1, QrCode.encode("")!!.version)
        // Version 40-L holds 2953 bytes.
        assertEquals(40, QrCode.encode("a".repeat(2953), QrCode.Ecc.L)!!.version)
        assertNull(QrCode.encode("a".repeat(2954), QrCode.Ecc.L))
        // UTF-8: "ü" is two bytes.
        assertEquals(2, QrCode.encode("ü".repeat(7) + "a")!!.version)
    }

    @Test
    fun finderPatternsAndOutside() {
        val qr = QrCode.encode("https://tunes.example/link?code=BCDF-GHJK")!!
        for ((ox, oy) in listOf(0 to 0, qr.size - 7 to 0, 0 to qr.size - 7)) {
            for (d in 0 until 7) {
                assertTrue(qr.isDark(ox + d, oy))
                assertTrue(qr.isDark(ox, oy + d))
            }
            assertFalse(qr.isDark(ox + 1, oy + 1))
            assertTrue(qr.isDark(ox + 3, oy + 3))
        }
        assertFalse(qr.isDark(-1, 0))
        assertFalse(qr.isDark(0, qr.size))
    }

    @Test
    fun alignmentPositions() {
        assertEquals(listOf(), QrCode.alignmentPositions(1).toList())
        assertEquals(listOf(6, 18), QrCode.alignmentPositions(2).toList())
        assertEquals(listOf(6, 22, 38), QrCode.alignmentPositions(7).toList())
        assertEquals(listOf(6, 34, 60, 86, 112, 138), QrCode.alignmentPositions(32).toList())
        assertEquals(listOf(6, 30, 58, 86, 114, 142, 170), QrCode.alignmentPositions(40).toList())
    }

    @Test
    fun badArguments() {
        assertFailsWith<IllegalArgumentException> { QrCode.encode("a", minVersion = 0) }
        assertFailsWith<IllegalArgumentException> { QrCode.encode("a", minVersion = 41) }
        assertFailsWith<IllegalArgumentException> { QrCode.encode("a", mask = 8) }
    }

    private operator fun <T> List<T>.component6() = this[5]
    private operator fun <T> List<T>.component7() = this[6]

    companion object {
        private const val ALPHA = "abcdefghijklmnopqrstuvwxyz0123456789-./:?=&"

        /** The texts [ZXING_VECTORS] were made from (lower-case letters keep ZXing in byte mode). */
        fun vectorText(len: Int, version: Int, level: Int): String = buildString {
            for (i in 0 until len) append(ALPHA[(i * 7 + version * 13 + level * 5) % ALPHA.length])
            set(0, 'x')
        }
    }
}

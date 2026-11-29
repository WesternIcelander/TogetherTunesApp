package io.siggi.togethertunes.shared.qr

/**
 * A QR code (ISO/IEC 18004, model 2) for the device code login's link, so each app draws it natively
 * without a QR library (PLAN.md A1). Byte mode only (the text's UTF-8 bytes, no ECI), versions 1–40,
 * all four error correction levels. The mask is chosen with the standard penalty rules, in the same way
 * as the server's ZXing (the tests compare against vectors ZXing made), so the app and the server draw
 * the same code for the same text.
 *
 * [size] modules per side, without a quiet zone (draw at least 4 light modules around it).
 * [isDark] (x = column, y = row; 0,0 is the top left).
 */
class QrCode private constructor(
    val version: Int,
    val errorCorrection: Ecc,
    val mask: Int,
    private val modules: BooleanArray,
) {
    val size: Int = version * 4 + 17

    fun isDark(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && modules[y * size + x]

    /** One string per row, `1` = dark, for tests and debugging. */
    fun rows(): List<String> = (0 until size).map { y -> buildString { for (x in 0 until size) append(if (isDark(x, y)) '1' else '0') } }

    /** Error correction level: about 7 %, 15 %, 25 % or 30 % of the code may be damaged. */
    enum class Ecc(internal val formatBits: Int) { L(1), M(0), Q(3), H(2) }

    companion object {
        /** Light modules the standard asks for around the code. */
        const val QUIET_ZONE = 4

        /**
         * The smallest QR code (version ≥ [minVersion]) holding [text] as UTF-8 at [ecc], or `null` when it
         * doesn't fit even version 40. [mask] 0–7 forces a mask (tests), else the lowest penalty wins.
         */
        fun encode(text: String, ecc: Ecc = Ecc.M, minVersion: Int = 1, mask: Int? = null): QrCode? =
            encodeBytes(text.encodeToByteArray(), ecc, minVersion, mask)

        fun encodeBytes(data: ByteArray, ecc: Ecc = Ecc.M, minVersion: Int = 1, mask: Int? = null): QrCode? {
            require(minVersion in 1..40) { "Bad version $minVersion" }
            require(mask == null || mask in 0..7) { "Bad mask $mask" }
            var version = minVersion
            while (true) {
                val capacityBits = numDataCodewords(version, ecc) * 8
                val usedBits = 4 + countBits(version) + data.size * 8
                if (data.size < (1 shl countBits(version)) && usedBits <= capacityBits) break
                if (version == 40) return null
                version++
            }
            return build(version, ecc, data, mask)
        }

        private fun countBits(version: Int) = if (version <= 9) 8 else 16

        private fun build(version: Int, ecc: Ecc, data: ByteArray, forcedMask: Int?): QrCode {
            // Data bits: mode 0100 (byte), count, bytes, terminator, byte padding, pad codewords.
            val capacityBytes = numDataCodewords(version, ecc)
            val bits = BitBuffer()
            bits.append(0x4, 4)
            bits.append(data.size, countBits(version))
            for (b in data) bits.append(b.toInt() and 0xFF, 8)
            bits.append(0, minOf(4, capacityBytes * 8 - bits.size))
            bits.append(0, (8 - bits.size % 8) % 8)
            var pad = 0xEC
            while (bits.size < capacityBytes * 8) {
                bits.append(pad, 8)
                pad = pad xor 0xEC xor 0x11
            }
            val codewords = addEccAndInterleave(bits.toBytes(), version, ecc)

            val matrix = Matrix(version * 4 + 17)
            matrix.drawFunctionPatterns(version, ecc)
            matrix.drawCodewords(codewords)
            val mask = forcedMask ?: (0..7).minBy { m ->
                // First lowest wins (ties keep the lower mask), as ZXing chooses.
                matrix.applyMask(m)
                matrix.drawFormatBits(ecc, m)
                val penalty = matrix.penalty()
                matrix.applyMask(m) // undo (XOR)
                penalty * 8 + m
            }
            matrix.applyMask(mask)
            matrix.drawFormatBits(ecc, mask)
            return QrCode(version, ecc, mask, matrix.dark)
        }

        // ---- error correction ----

        private fun addEccAndInterleave(data: IntArray, version: Int, ecc: Ecc): IntArray {
            val numBlocks = NUM_BLOCKS[ecc.ordinal][version]
            val blockEccLen = ECC_PER_BLOCK[ecc.ordinal][version]
            val rawCodewords = numRawDataModules(version) / 8
            val numShortBlocks = numBlocks - rawCodewords % numBlocks
            val shortBlockLen = rawCodewords / numBlocks
            val divisor = reedSolomonDivisor(blockEccLen)
            val blocks = ArrayList<IntArray>(numBlocks)
            var k = 0
            for (i in 0 until numBlocks) {
                val len = shortBlockLen - blockEccLen + (if (i < numShortBlocks) 0 else 1)
                val dat = data.copyOfRange(k, k + len)
                k += len
                val eccBytes = reedSolomonRemainder(dat, divisor)
                // Short blocks get a placeholder so every block has the same length; it is skipped below.
                val block = IntArray(shortBlockLen + 1)
                dat.copyInto(block, 0)
                eccBytes.copyInto(block, shortBlockLen + 1 - blockEccLen)
                blocks += block
            }
            val result = IntArray(rawCodewords)
            var n = 0
            for (i in 0 until shortBlockLen + 1) {
                for (j in 0 until numBlocks) {
                    if (i != shortBlockLen - blockEccLen || j >= numShortBlocks) result[n++] = blocks[j][i]
                }
            }
            check(n == rawCodewords)
            return result
        }

        private fun reedSolomonDivisor(degree: Int): IntArray {
            val result = IntArray(degree)
            result[degree - 1] = 1
            var root = 1
            for (i in 0 until degree) {
                for (j in 0 until degree) {
                    result[j] = gfMultiply(result[j], root)
                    if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
                }
                root = gfMultiply(root, 0x02)
            }
            return result
        }

        private fun reedSolomonRemainder(data: IntArray, divisor: IntArray): IntArray {
            val result = IntArray(divisor.size)
            for (b in data) {
                val factor = b xor result[0]
                result.copyInto(result, 0, 1, result.size)
                result[result.size - 1] = 0
                for (i in result.indices) result[i] = result[i] xor gfMultiply(divisor[i], factor)
            }
            return result
        }

        /** Multiplication in GF(2^8) modulo x^8 + x^4 + x^3 + x^2 + 1. */
        private fun gfMultiply(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor (((y ushr i) and 1) * x)
            }
            return z
        }

        // ---- capacities ----

        /** Modules left for data and error correction codewords (remainder bits included). */
        private fun numRawDataModules(version: Int): Int {
            var result = (16 * version + 128) * version + 64
            if (version >= 2) {
                val numAlign = version / 7 + 2
                result -= (25 * numAlign - 10) * numAlign - 55
                if (version >= 7) result -= 36
            }
            return result
        }

        private fun numDataCodewords(version: Int, ecc: Ecc): Int =
            numRawDataModules(version) / 8 - ECC_PER_BLOCK[ecc.ordinal][version] * NUM_BLOCKS[ecc.ordinal][version]

        internal fun alignmentPositions(version: Int): IntArray {
            if (version == 1) return IntArray(0)
            val numAlign = version / 7 + 2
            val step = (version * 8 + numAlign * 3 + 5) / (numAlign * 4 - 4) * 2
            val result = IntArray(numAlign)
            result[0] = 6
            var pos = version * 4 + 17 - 7
            for (i in numAlign - 1 downTo 1) {
                result[i] = pos
                pos -= step
            }
            return result
        }

        // ISO/IEC 18004 table 9, by level (L, M, Q, H) and version (index 0 unused).
        private val ECC_PER_BLOCK = arrayOf(
            intArrayOf(-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28),
            intArrayOf(-1, 13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
        )
        private val NUM_BLOCKS = arrayOf(
            intArrayOf(-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25),
            intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49),
            intArrayOf(-1, 1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68),
            intArrayOf(-1, 1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81),
        )
    }

    private class BitBuffer {
        private val bits = ArrayList<Boolean>()
        val size: Int get() = bits.size

        fun append(value: Int, length: Int) {
            for (i in length - 1 downTo 0) bits += ((value ushr i) and 1) != 0
        }

        fun toBytes(): IntArray = IntArray(bits.size / 8) { i ->
            var b = 0
            for (j in 0 until 8) b = (b shl 1) or (if (bits[i * 8 + j]) 1 else 0)
            b
        }
    }

    private class Matrix(val size: Int) {
        val dark = BooleanArray(size * size)
        private val function = BooleanArray(size * size)

        private fun set(x: Int, y: Int, isDark: Boolean) {
            dark[y * size + x] = isDark
            function[y * size + x] = true
        }

        private fun get(x: Int, y: Int) = dark[y * size + x]

        fun drawFunctionPatterns(version: Int, ecc: Ecc) {
            for (i in 0 until size) {
                set(6, i, i % 2 == 0)
                set(i, 6, i % 2 == 0)
            }
            drawFinder(3, 3)
            drawFinder(size - 4, 3)
            drawFinder(3, size - 4)
            val align = alignmentPositions(version)
            val n = align.size
            for (i in 0 until n) for (j in 0 until n) {
                if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue
                for (dy in -2..2) for (dx in -2..2) set(align[i] + dx, align[j] + dy, maxOf(abs(dx), abs(dy)) != 1)
            }
            drawFormatBits(ecc, 0) // reserves the area; drawn again with the chosen mask
            if (version >= 7) {
                var rem = version
                repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
                val bits = (version shl 12) or rem
                for (i in 0 until 18) {
                    val bit = ((bits ushr i) and 1) != 0
                    val a = size - 11 + i % 3
                    val b = i / 3
                    set(a, b, bit)
                    set(b, a, bit)
                }
            }
        }

        private fun drawFinder(x: Int, y: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = maxOf(abs(dx), abs(dy))
                val xx = x + dx
                val yy = y + dy
                if (xx in 0 until size && yy in 0 until size) set(xx, yy, dist != 2 && dist != 4)
            }
        }

        fun drawFormatBits(ecc: Ecc, mask: Int) {
            val data = (ecc.formatBits shl 3) or mask
            var rem = data
            repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
            val bits = ((data shl 10) or rem) xor 0x5412
            fun bit(i: Int) = ((bits ushr i) and 1) != 0
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6))
            set(8, 8, bit(7))
            set(7, 8, bit(8))
            for (i in 9 until 15) set(14 - i, 8, bit(i))
            for (i in 0 until 8) set(size - 1 - i, 8, bit(i))
            for (i in 8 until 15) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true) // the dark module
        }

        fun drawCodewords(codewords: IntArray) {
            var i = 0
            val total = codewords.size * 8
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) {
                    for (j in 0..1) {
                        val x = right - j
                        val upward = ((right + 1) and 2) == 0
                        val y = if (upward) size - 1 - vert else vert
                        if (!function[y * size + x] && i < total) {
                            dark[y * size + x] = ((codewords[i ushr 3] ushr (7 - (i and 7))) and 1) != 0
                            i++
                        }
                    }
                }
                right -= 2
            }
        }

        /** XORs [mask] over the non-function modules (so applying it twice undoes it). */
        fun applyMask(mask: Int) {
            for (y in 0 until size) for (x in 0 until size) {
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                val idx = y * size + x
                if (invert && !function[idx]) dark[idx] = !dark[idx]
            }
        }

        /** The mask penalty (ISO/IEC 18004 7.8.3), computed like ZXing's `MaskUtil`. */
        fun penalty(): Int = rule1(true) + rule1(false) + rule2() + rule3() + rule4()

        private fun cell(a: Int, b: Int, horizontal: Boolean) = if (horizontal) get(b, a) else get(a, b)

        private fun rule1(horizontal: Boolean): Int {
            var penalty = 0
            for (i in 0 until size) {
                var run = 0
                var prev: Boolean? = null
                for (j in 0 until size) {
                    val bit = cell(i, j, horizontal)
                    if (bit == prev) {
                        run++
                    } else {
                        if (run >= 5) penalty += 3 + (run - 5)
                        run = 1
                        prev = bit
                    }
                }
                if (run >= 5) penalty += 3 + (run - 5)
            }
            return penalty
        }

        private fun rule2(): Int {
            var n = 0
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val v = get(x, y)
                if (v == get(x + 1, y) && v == get(x, y + 1) && v == get(x + 1, y + 1)) n++
            }
            return 3 * n
        }

        private fun rule3(): Int {
            var n = 0
            for (y in 0 until size) for (x in 0 until size) {
                if (x + 6 < size && isFinderLike { get(x + it, y) } &&
                    (isLight(x - 4, x) { get(it, y) } || isLight(x + 7, x + 11) { get(it, y) })
                ) n++
                if (y + 6 < size && isFinderLike { get(x, y + it) } &&
                    (isLight(y - 4, y) { get(x, it) } || isLight(y + 7, y + 11) { get(x, it) })
                ) n++
            }
            return 40 * n
        }

        private inline fun isFinderLike(at: (Int) -> Boolean): Boolean =
            at(0) && !at(1) && at(2) && at(3) && at(4) && !at(5) && at(6)

        /** Four light modules in `from until to`; as in ZXing, a run that leaves the code doesn't count. */
        private inline fun isLight(from: Int, to: Int, at: (Int) -> Boolean): Boolean {
            if (from < 0 || to > size) return false
            for (i in from until to) if (at(i)) return false
            return true
        }

        private fun rule4(): Int {
            val darkCount = dark.count { it }
            val total = size * size
            return abs(darkCount * 2 - total) * 10 / total * 10
        }

        private fun abs(v: Int) = if (v < 0) -v else v
    }
}

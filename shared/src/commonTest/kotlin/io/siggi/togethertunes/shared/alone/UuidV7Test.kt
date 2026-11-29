package io.siggi.togethertunes.shared.alone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [UuidV7Generator]: the server's format and checks, the time in the id, and order within a millisecond. */
class UuidV7Test {
    @Test
    fun idsAreCanonicalAndCarryTheirTime() {
        val g = UuidV7Generator({ 1_795_300_000_123L })
        val id = g.next()
        assertTrue(UuidV7Generator.isValid(id), id)
        assertEquals(1_795_300_000_123L, UuidV7Generator.timestampMs(id))
        assertEquals('7', id[14])
        assertTrue(id[19] in "89ab")
    }

    @Test
    fun idsMadeInTheSameMillisecondKeepTheirOrder() {
        var t = 1_000L
        val g = UuidV7Generator({ t }, { ByteArray(it) { 0xFF.toByte() } })
        val ids = (1..50).map { g.next() }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { UuidV7Generator.isValid(it) })
        // all-ones random bits overflow at once: the next millisecond is borrowed
        assertTrue(UuidV7Generator.timestampMs(ids.last()) > 1_000L)
        t = 0 // the clock going back never makes an older id
        val later = g.next()
        assertTrue(later > ids.last())
        // random ids differ
        val r = UuidV7Generator()
        assertTrue(r.next() != r.next())
    }

    @Test
    fun theServersValidity() {
        assertTrue(UuidV7Generator.isValid("0193c000-1111-7222-8333-444455556666"))
        assertFalse(UuidV7Generator.isValid("0193C000-1111-7222-8333-444455556666"), "uppercase")
        assertFalse(UuidV7Generator.isValid("0193c000-1111-4222-8333-444455556666"), "version 4")
        assertFalse(UuidV7Generator.isValid("0193c000-1111-7222-c333-444455556666"), "variant")
        assertFalse(UuidV7Generator.isValid("0193c000111172228333444455556666"))
        assertFalse(UuidV7Generator.isValid(null))
    }
}

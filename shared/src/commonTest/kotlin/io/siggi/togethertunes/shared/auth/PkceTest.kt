package io.siggi.togethertunes.shared.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PkceTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    @Test
    fun sha256Vectors() {
        // FIPS 180-4 examples and the padding edges (55, 56, 63, 64 bytes).
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(Sha256.digest(ByteArray(0))))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(Sha256.digest("abc".encodeToByteArray())))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hex(Sha256.digest("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())),
        )
        assertEquals("9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318", hex(Sha256.digest("a".repeat(55).encodeToByteArray())))
        assertEquals("b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a", hex(Sha256.digest("a".repeat(56).encodeToByteArray())))
        assertEquals("7d3e74a05d7db15bce4ad9ec0658ea98e3f06eeecf16b4c6fff2da457ddc2f34", hex(Sha256.digest("a".repeat(63).encodeToByteArray())))
        assertEquals("ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb", hex(Sha256.digest("a".repeat(64).encodeToByteArray())))
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", hex(Sha256.digest(ByteArray(1_000_000) { 'a'.code.toByte() })))
    }

    @Test
    fun rfc7636Example() {
        // RFC 7636 Appendix B (also the example in apps.md#logging-in).
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challengeOf("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun generatedPair() {
        val pair = Pkce.generate()
        assertEquals(43, pair.verifier.length)
        assertTrue(Pkce.isValidVerifier(pair.verifier))
        assertEquals(Pkce.challengeOf(pair.verifier), pair.challenge)
        assertEquals(43, pair.challenge.length)
        assertFalse(pair.toString().contains(pair.verifier))
        val others = List(20) { Pkce.generate().verifier }.toSet()
        assertEquals(20, others.size)
        assertFalse(pair.verifier in others)
    }

    @Test
    fun state() {
        val a = Pkce.newState()
        assertEquals(43, a.length)
        assertTrue(a.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' })
        assertNotEquals(a, Pkce.newState())
    }

    @Test
    fun verifierRules() {
        assertFalse(Pkce.isValidVerifier("a".repeat(42)))
        assertTrue(Pkce.isValidVerifier("a".repeat(43)))
        assertTrue(Pkce.isValidVerifier("A-._~z09".repeat(16)))
        assertFalse(Pkce.isValidVerifier("a".repeat(129)))
        assertFalse(Pkce.isValidVerifier("a".repeat(42) + "+"))
        assertFailsWith<IllegalArgumentException> { Pkce.challengeOf("short") }
    }
}

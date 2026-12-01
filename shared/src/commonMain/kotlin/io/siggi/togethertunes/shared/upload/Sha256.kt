package io.siggi.togethertunes.shared.upload

/**
 * SHA-256 of [data] with the platform's own implementation (the JDK's `MessageDigest` on Android and
 * desktop, CommonCrypto on Apple), for the content ID's 8 MiB pieces: much faster than common code on
 * multi-GB files.
 */
internal expect fun platformSha256(data: ByteArray): ByteArray

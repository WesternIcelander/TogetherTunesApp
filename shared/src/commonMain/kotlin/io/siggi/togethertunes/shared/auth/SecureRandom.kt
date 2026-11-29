package io.siggi.togethertunes.shared.auth

/** [size] bytes from the platform's cryptographically secure random generator. */
internal expect fun secureRandomBytes(size: Int): ByteArray

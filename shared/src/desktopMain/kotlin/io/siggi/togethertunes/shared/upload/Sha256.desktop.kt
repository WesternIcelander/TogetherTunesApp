package io.siggi.togethertunes.shared.upload

import java.security.MessageDigest

internal actual fun platformSha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

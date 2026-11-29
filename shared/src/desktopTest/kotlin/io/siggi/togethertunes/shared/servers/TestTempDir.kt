package io.siggi.togethertunes.shared.servers

internal actual fun testTempDir(): String = System.getProperty("java.io.tmpdir").trimEnd(java.io.File.separatorChar)

package io.siggi.togethertunes.shared.servers

import platform.Foundation.NSTemporaryDirectory

internal actual fun testTempDir(): String = NSTemporaryDirectory().trimEnd('/')

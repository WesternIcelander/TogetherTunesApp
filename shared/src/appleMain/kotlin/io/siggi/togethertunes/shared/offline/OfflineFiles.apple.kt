package io.siggi.togethertunes.shared.offline

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager

@OptIn(ExperimentalForeignApi::class)
internal actual fun createDirectories(path: String) {
    NSFileManager.defaultManager.createDirectoryAtPath(path, true, null, null)
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun deleteFile(path: String) {
    val files = NSFileManager.defaultManager
    if (files.fileExistsAtPath(path)) files.removeItemAtPath(path, null)
}

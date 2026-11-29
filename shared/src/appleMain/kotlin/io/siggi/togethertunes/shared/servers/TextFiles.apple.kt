package io.siggi.togethertunes.shared.servers

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringByDeletingLastPathComponent
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual fun readTextFile(path: String): String? {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
    return NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
        ?: throw ServerListStorageException("Could not read $path")
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun writeTextFileAtomically(path: String, text: String) {
    val folder = NSString.create(string = path).stringByDeletingLastPathComponent
    if (folder.isNotEmpty() && !NSFileManager.defaultManager.createDirectoryAtPath(folder, true, null, null)) {
        throw ServerListStorageException("Could not create $folder")
    }
    // `atomically`: Foundation writes a temporary file and renames it over the old one.
    if (!NSString.create(string = text).writeToFile(path, true, NSUTF8StringEncoding, null)) {
        throw ServerListStorageException("Could not write $path")
    }
}

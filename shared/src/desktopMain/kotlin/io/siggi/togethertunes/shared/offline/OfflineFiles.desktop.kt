package io.siggi.togethertunes.shared.offline

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

internal actual fun createDirectories(path: String) {
    Files.createDirectories(Paths.get(path))
}

internal actual fun deleteFile(path: String) {
    File(path).delete()
}

package io.siggi.togethertunes.shared.servers

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

internal actual fun readTextFile(path: String): String? = try {
    String(Files.readAllBytes(Paths.get(path)), Charsets.UTF_8)
} catch (_: NoSuchFileException) {
    null
} catch (e: IOException) {
    throw ServerListStorageException("Could not read $path", e)
}

internal actual fun writeTextFileAtomically(path: String, text: String) {
    val target = Paths.get(path).toAbsolutePath()
    var temp: Path? = null
    try {
        target.parent?.let { Files.createDirectories(it) }
        temp = Files.createTempFile(target.parent, target.fileName.toString(), ".tmp")
        Files.write(temp, text.toByteArray(Charsets.UTF_8))
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
        }
        temp = null
    } catch (e: IOException) {
        throw ServerListStorageException("Could not write $path", e)
    } finally {
        temp?.let { runCatching { Files.deleteIfExists(it) } }
    }
}

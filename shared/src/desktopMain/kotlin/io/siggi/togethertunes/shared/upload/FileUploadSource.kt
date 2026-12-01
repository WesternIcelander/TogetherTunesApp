package io.siggi.togethertunes.shared.upload

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/** A file on disk to upload (the desktop app's file dialog and drops). Size and time are read once. */
class FileUploadSource(val file: File) : UploadSource {
    override val name: String = file.name
    override val size: Long = file.length()
    override val lastModified: Long = file.lastModified()
    override val type: String = try {
        java.nio.file.Files.probeContentType(file.toPath()).orEmpty()
    } catch (_: Exception) {
        "" // unknown: the rules go by the extension
    }

    override suspend fun read(start: Long, end: Long): ByteArray = withContext(Dispatchers.IO) {
        require(start in 0..end && end <= size) { "Bad range $start-$end of $size" }
        RandomAccessFile(file, "r").use { f ->
            f.seek(start)
            val out = ByteArray((end - start).toInt())
            f.readFully(out)
            out
        }
    }

    override fun toString(): String = "FileUploadSource(${file.name})"
}

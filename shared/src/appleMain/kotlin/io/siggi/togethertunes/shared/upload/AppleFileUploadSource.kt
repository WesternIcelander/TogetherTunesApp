package io.siggi.togethertunes.shared.upload

import io.siggi.togethertunes.shared.platform.bytesOfData
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.Foundation.NSDate
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.closeFile
import platform.Foundation.fileHandleForReadingFromURL
import platform.Foundation.readDataOfLength
import platform.Foundation.seekToFileOffset
import platform.Foundation.timeIntervalSince1970

/**
 * A file picked with the document picker (`fileImporter`) to upload. The picker's URLs are security-scoped: access is
 * started here and given back by [close] (the uploads close their files once the batch is through). Size and time are
 * read once; the file is read piece by piece, so memory stays bounded for multi-GB videos.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class AppleFileUploadSource(private val url: NSURL) : UploadSource {
    private var scoped: Boolean = url.startAccessingSecurityScopedResource()

    override val name: String = url.lastPathComponent ?: "file" // not-ui
    override val size: Long
    override val lastModified: Long

    init {
        val attrs = url.path?.let { NSFileManager.defaultManager.attributesOfItemAtPath(it, null) }
        size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
        lastModified = ((attrs?.get(NSFileModificationDate) as? NSDate)?.timeIntervalSince1970?.times(1000))?.toLong() ?: 0L
    }

    override suspend fun read(start: Long, end: Long): ByteArray = withContext(Dispatchers.IO) {
        require(start in 0..end && end <= size) { "Bad range $start-$end of $size" }
        val handle = NSFileHandle.fileHandleForReadingFromURL(url, null) ?: throw IllegalStateException("The file can't be read")
        try {
            handle.seekToFileOffset(start.toULong())
            val data = handle.readDataOfLength((end - start).toULong())
            val bytes = bytesOfData(data)
            if (bytes.size.toLong() != end - start) throw IllegalStateException("The file changed while it was uploading")
            bytes
        } finally {
            handle.closeFile()
        }
    }

    override fun close() {
        if (scoped) url.stopAccessingSecurityScopedResource()
        scoped = false
    }

    override fun toString(): String = "AppleFileUploadSource($name)"
}

package io.siggi.togethertunes.android.upload

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.ui.library.FilePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * "+ Upload files" on Android: the Storage Access Framework's document picker (several files, audio and video).
 * The files are read through the content resolver while they upload.
 */
@Composable
fun rememberAndroidFilePicker(): FilePicker {
    val context = LocalContext.current.applicationContext
    val pending = remember { arrayOfNulls<(List<UploadSource>) -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val done = pending[0] ?: return@rememberLauncherForActivityResult
        pending[0] = null
        if (uris.isNotEmpty()) done(uris.map { ContentUploadSource.of(context, it) })
    }
    return remember(launcher) {
        FilePicker { onPicked ->
            pending[0] = onPicked
            launcher.launch(arrayOf("audio/*", "video/*")) // not-ui
        }
    }
}

/** Administration's Import a music library: the document picker for one zip file (the export). */
@Composable
fun rememberAndroidZipPicker(): FilePicker {
    val context = LocalContext.current.applicationContext
    val pending = remember { arrayOfNulls<(List<UploadSource>) -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val done = pending[0] ?: return@rememberLauncherForActivityResult
        pending[0] = null
        if (uri != null) done(listOf(ContentUploadSource.of(context, uri)))
    }
    return remember(launcher) {
        FilePicker { onPicked ->
            pending[0] = onPicked
            launcher.launch(arrayOf("application/zip", "application/x-zip-compressed")) // not-ui
        }
    }
}

/** Administration's uploads: the document picker for one font or card image. */
@Composable
fun rememberAndroidAdminFilePicker(): io.siggi.togethertunes.ui.admin.AdminFilePicker {
    val context = LocalContext.current.applicationContext
    val pending = remember { arrayOfNulls<(UploadSource) -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val done = pending[0] ?: return@rememberLauncherForActivityResult
        pending[0] = null
        if (uri != null) done(ContentUploadSource.of(context, uri))
    }
    return remember(launcher) {
        io.siggi.togethertunes.ui.admin.AdminFilePicker { kind, onPicked ->
            pending[0] = onPicked
            val types = when (kind) {
                // Font files come with many types (or none) depending on the provider; the server checks the file.
                io.siggi.togethertunes.ui.admin.AdminFileKind.FONT -> arrayOf(
                    "font/ttf", "font/otf", "font/sfnt", "application/x-font-ttf", "application/x-font-otf", // not-ui
                    "application/font-sfnt", "application/vnd.ms-opentype", "application/octet-stream", // not-ui
                )
                io.siggi.togethertunes.ui.admin.AdminFileKind.CARD_IMAGE -> arrayOf("image/png", "image/jpeg") // not-ui
            }
            launcher.launch(types)
        }
    }
}

/**
 * A document picked with the Storage Access Framework. Name, size, time and type come from the provider; the read
 * permission is kept while the upload runs (it can go on in the background) and given back by [close]. Pieces are
 * read with a seek where the provider gives a file descriptor, else by skipping through a stream.
 */
class ContentUploadSource private constructor(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val name: String,
    override val size: Long,
    override val lastModified: Long,
    override val type: String,
    private var persisted: Boolean,
) : UploadSource {
    override suspend fun read(start: Long, end: Long): ByteArray = withContext(Dispatchers.IO) {
        require(start in 0..end && end <= size) { "Bad range $start-$end of $size" }
        val out = ByteArray((end - start).toInt())
        val pfd = try {
            resolver.openFileDescriptor(uri, "r")
        } catch (_: Exception) {
            null
        }
        if (pfd != null) {
            pfd.use { d ->
                FileInputStream(d.fileDescriptor).use { input ->
                    val ch = input.channel
                    try {
                        ch.position(start)
                        val buf = ByteBuffer.wrap(out)
                        while (buf.hasRemaining()) if (ch.read(buf) < 0) throw IOException("The file ended early")
                        return@withContext out
                    } catch (_: IOException) {
                        // Not seekable (a pipe): read through a stream below.
                    }
                }
            }
        }
        val input = resolver.openInputStream(uri) ?: throw IOException("The file can't be read")
        input.use { s ->
            var skip = start
            while (skip > 0) {
                val n = s.skip(skip)
                if (n <= 0) throw IOException("The file ended early")
                skip -= n
            }
            var off = 0
            while (off < out.size) {
                val n = s.read(out, off, out.size - off)
                if (n < 0) throw IOException("The file ended early")
                off += n
            }
        }
        out
    }

    override fun close() {
        if (!persisted) return
        persisted = false
        try {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // Already gone.
        }
    }

    override fun toString(): String = "ContentUploadSource($name)"

    companion object {
        fun of(context: Context, uri: Uri): ContentUploadSource {
            val resolver = context.contentResolver
            // Keep reading it while the app is in the background (the picker's grant ends with the activity otherwise).
            val persisted = try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            } catch (_: Exception) {
                false
            }
            var name = ""
            var size = -1L
            var modified = 0L
            try {
                resolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val s = c.getColumnIndex(OpenableColumns.SIZE)
                        val m = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                        if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                        if (m >= 0 && !c.isNull(m)) modified = c.getLong(m)
                    }
                }
            } catch (_: Exception) {
                // The provider says little: the defaults below.
            }
            if (size < 0) size = try {
                resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
            } catch (_: Exception) {
                0L
            }
            val type = try {
                resolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            return ContentUploadSource(resolver, uri, name.ifEmpty { uri.lastPathSegment ?: "file" }, size, modified, type.orEmpty(), persisted) // not-ui
        }
    }
}

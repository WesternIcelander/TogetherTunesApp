package io.siggi.togethertunes.desktop

import io.siggi.togethertunes.shared.upload.FileUploadSource
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.viewmodel.FileInfo
import io.siggi.togethertunes.shared.viewmodel.isMediaFile
import io.siggi.togethertunes.ui.library.FilePicker
import java.awt.FileDialog
import java.awt.Frame

/**
 * "+ Upload files" on the desktop: the system's file dialog (AWT's, native on macOS and Windows), several files at
 * once, offering audio and video files where the dialog filters (macOS, Linux; Windows shows every file and the
 * uploads skip what isn't audio or video where the target needs that).
 */
class DesktopFilePicker(private val title: String = "Upload files") : FilePicker {
    override fun pick(onPicked: (List<UploadSource>) -> Unit) {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.isMultipleMode = true
        dialog.setFilenameFilter { _, name -> isMediaFile(FileInfo(name)) }
        dialog.isVisible = true
        val files = dialog.files.orEmpty().filter { it.isFile }
        if (files.isNotEmpty()) onPicked(files.map { FileUploadSource(it) })
    }
}

/** Administration's Import a music library: the system's file dialog for one `.zip` export. */
class DesktopZipPicker(private val title: String = io.siggi.togethertunes.shared.viewmodel.LibraryImportRules.PICKER_TITLE) : FilePicker {
    override fun pick(onPicked: (List<UploadSource>) -> Unit) {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.isMultipleMode = false
        dialog.setFilenameFilter { _, name -> io.siggi.togethertunes.shared.viewmodel.LibraryImportRules.isZipName(name) }
        dialog.isVisible = true
        val file = dialog.files.orEmpty().firstOrNull { it.isFile } ?: return
        onPicked(listOf(FileUploadSource(file)))
    }
}

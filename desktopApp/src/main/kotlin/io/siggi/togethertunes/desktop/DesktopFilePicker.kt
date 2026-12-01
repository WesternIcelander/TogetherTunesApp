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

/** Administration's uploads: the system's file dialog for one font (`.ttf`, `.otf`) or card image (`.png`, `.jpg`). */
class DesktopAdminFilePicker : io.siggi.togethertunes.ui.admin.AdminFilePicker {
    override fun pick(kind: io.siggi.togethertunes.ui.admin.AdminFileKind, onPicked: (UploadSource) -> Unit) {
        val font = kind == io.siggi.togethertunes.ui.admin.AdminFileKind.FONT
        val title = if (font) io.siggi.togethertunes.shared.viewmodel.ServerAdminRules.FONT_PICKER_TITLE else io.siggi.togethertunes.shared.viewmodel.ServerAdminRules.CARD_PICKER_TITLE
        val endings = if (font) listOf(".ttf", ".otf") else listOf(".png", ".jpg", ".jpeg") // not-ui
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.isMultipleMode = false
        dialog.setFilenameFilter { _, name -> endings.any { name.lowercase().endsWith(it) } }
        dialog.isVisible = true
        val file = dialog.files.orEmpty().firstOrNull { it.isFile } ?: return
        onPicked(FileUploadSource(file))
    }
}

package io.siggi.togethertunes.desktop

import io.siggi.togethertunes.shared.viewmodel.artworkTypeOf
import io.siggi.togethertunes.ui.library.ImagePicker
import io.siggi.togethertunes.ui.library.PickedImage
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * Replace artwork's picker on the desktop: the system's file dialog (AWT's, native on macOS and Windows), offering
 * JPEG, PNG and WebP images. The type comes from the file's extension; the server checks the bytes.
 */
class DesktopImagePicker(private val title: String = "Replace artwork") : ImagePicker {
    override fun pick(onPicked: (PickedImage?) -> Unit) {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.setFilenameFilter { _, name -> artworkTypeOf(name) in IMAGE_TYPES }
        dialog.file = "*.jpg;*.jpeg;*.png;*.webp" // not-ui
        dialog.isVisible = true
        val name = dialog.file
        val dir = dialog.directory
        if (name == null || dir == null) {
            onPicked(null)
            return
        }
        val file = File(dir, name)
        onPicked(PickedImage(file.name, artworkTypeOf(file.name), file.length()) { file.readBytes() })
    }

    private companion object {
        val IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/webp") // not-ui
    }
}

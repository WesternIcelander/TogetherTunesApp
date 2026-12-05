@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package io.siggi.togethertunes.ui.dnd

import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.DragAndDropTransferable
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.geometry.Offset
import io.siggi.togethertunes.shared.upload.FileUploadSource
import io.siggi.togethertunes.shared.viewmodel.DRAG_TYPE
import io.siggi.togethertunes.shared.viewmodel.DragPayload
import io.siggi.togethertunes.shared.viewmodel.DropContent
import io.siggi.togethertunes.shared.viewmodel.Dropped
import io.siggi.togethertunes.shared.viewmodel.decodePayload
import io.siggi.togethertunes.shared.viewmodel.dropContent
import io.siggi.togethertunes.shared.viewmodel.encodePayload
import io.siggi.togethertunes.shared.viewmodel.textFromDrop
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.File

/**
 * System drags on the desktop (AWT's drag and drop through Compose): files from the file manager (Finder, Explorer,
 * the Linux file managers), links from browsers and other apps, and the app's own drags going out (the songs' links as
 * text and as a URI list, so a browser, a chat or a text field takes them) and coming back (our payload). [scale] is
 * the window's density (AWT's points to Compose's pixels).
 */
class DesktopSystemDragDrop(private val scale: () -> Float = { 1f }) : SystemDragDrop {
    override fun content(event: DragAndDropEvent): DropContent = content(event.awtTransferable)

    override fun payload(event: DragAndDropEvent): DragPayload? = payload(event.awtTransferable)

    override fun position(event: DragAndDropEvent): Offset {
        val p = when (val e = event.nativeEvent) {
            is java.awt.dnd.DropTargetDragEvent -> e.location
            is java.awt.dnd.DropTargetDropEvent -> e.location
            else -> null
        } ?: return Offset.Unspecified
        val s = scale()
        return Offset(p.x * s, p.y * s)
    }

    override fun dropped(event: DragAndDropEvent): Dropped? = dropped(event.awtTransferable)

    override fun transfer(payload: DragPayload, links: List<String>, label: String): DragAndDropTransferData =
        DragAndDropTransferData(
            DragAndDropTransferable(SongsTransferable(encodePayload(payload), links)),
            supportedActions = listOf(DragAndDropTransferAction.Copy),
        )

    companion object {
        /** Our payload ([DRAG_TYPE]) as a flavor. */
        val PAYLOAD: DataFlavor = DataFlavor("$DRAG_TYPE;class=java.lang.String", "TogetherTunes songs") // not-ui
        /** `text/uri-list` (links from browsers; files on some Linux desktops). */
        val URI_LIST: DataFlavor = DataFlavor("text/uri-list;class=java.lang.String", "URI list") // not-ui

        /** The web's data types of [t] (what [dropContent] reads): ours, "Files", "text/uri-list", "text/plain". */
        fun types(t: Transferable): List<String> = buildList {
            val flavors = t.transferDataFlavors.orEmpty()
            if (flavors.any { it.isMimeTypeEqual(PAYLOAD) }) add(DRAG_TYPE)
            if (flavors.any { it == DataFlavor.javaFileListFlavor }) add("Files") // not-ui
            if (flavors.any { it.isMimeTypeEqual(URI_LIST) }) add("text/uri-list") // not-ui
            if (flavors.any { it == DataFlavor.stringFlavor }) add("text/plain") // not-ui
        }

        fun content(t: Transferable): DropContent = dropContent(types(t))

        fun payload(t: Transferable): DragPayload? =
            if (content(t) == DropContent.INTERNAL) decodePayload(text(t, t.transferDataFlavors.first { it.isMimeTypeEqual(PAYLOAD) })) else null

        /** What was dropped: our payload, the files (folders and the like left out), or the first link. */
        fun dropped(t: Transferable): Dropped? = when (content(t)) {
            DropContent.INTERNAL -> payload(t)?.let { Dropped.Internal(it) }
            DropContent.FILES -> {
                val files = try {
                    (t.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>).orEmpty().filterIsInstance<File>().filter { it.isFile }
                } catch (_: Exception) {
                    emptyList()
                }
                if (files.isEmpty()) null else Dropped.Files(files.map { FileUploadSource(it) })
            }
            DropContent.TEXT -> {
                val uri = t.transferDataFlavors.firstOrNull { it.isMimeTypeEqual(URI_LIST) && it.representationClass == String::class.java }
                Dropped.Text(textFromDrop(uri?.let { text(t, it) }.orEmpty(), if (t.isDataFlavorSupported(DataFlavor.stringFlavor)) text(t, DataFlavor.stringFlavor).orEmpty() else ""))
            }
            DropContent.NONE -> null
        }

        private fun text(t: Transferable, f: DataFlavor): String? = try {
            t.getTransferData(f) as? String
        } catch (_: UnsupportedFlavorException) {
            null
        } catch (_: java.io.IOException) {
            null
        }
    }
}

/** The songs of a drag going out: our payload, and their links as plain text and as a URI list. */
class SongsTransferable(private val payload: String, private val links: List<String>) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> =
        arrayOf(DesktopSystemDragDrop.PAYLOAD, DesktopSystemDragDrop.URI_LIST, DataFlavor.stringFlavor)

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = transferDataFlavors.any { it.equals(flavor) }

    override fun getTransferData(flavor: DataFlavor): Any = when {
        flavor.equals(DesktopSystemDragDrop.PAYLOAD) -> payload
        flavor.equals(DesktopSystemDragDrop.URI_LIST) -> links.joinToString("\r\n", postfix = "\r\n")
        flavor.equals(DataFlavor.stringFlavor) -> links.joinToString("\n")
        else -> throw UnsupportedFlavorException(flavor)
    }
}

package io.siggi.togethertunes.android.dnd

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.view.DragEvent
import android.view.View
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.geometry.Offset
import io.siggi.togethertunes.android.upload.ContentUploadSource
import io.siggi.togethertunes.shared.viewmodel.DRAG_TYPE
import io.siggi.togethertunes.shared.viewmodel.DragPayload
import io.siggi.togethertunes.shared.viewmodel.DropContent
import io.siggi.togethertunes.shared.viewmodel.Dropped
import io.siggi.togethertunes.shared.viewmodel.decodePayload
import io.siggi.togethertunes.shared.viewmodel.dropContent
import io.siggi.togethertunes.shared.viewmodel.encodePayload
import io.siggi.togethertunes.shared.viewmodel.linkFromDrop
import io.siggi.togethertunes.ui.dnd.SystemDragDrop

/**
 * System drags on Android (tablets in split screen or free-form windows; the View's drag and drop through Compose):
 * files from the Files app and other apps (content URIs, read with the drop's permission), links from browsers, and
 * the app's own drags going out to other apps (the songs' links as text) and coming back (our payload rides along as
 * the drag's local state).
 */
class AndroidSystemDragDrop(private val activity: Activity) : SystemDragDrop {
    override fun content(event: DragAndDropEvent): DropContent = dropContent(types(event.toAndroidDragEvent()))

    override fun payload(event: DragAndDropEvent): DragPayload? = (event.toAndroidDragEvent().localState as? String)?.let { decodePayload(it) }

    override fun position(event: DragAndDropEvent): Offset {
        val e = event.toAndroidDragEvent()
        return Offset(e.x, e.y)
    }

    override fun dropped(event: DragAndDropEvent): Dropped? {
        val e = event.toAndroidDragEvent()
        payload(event)?.let { return Dropped.Internal(it) }
        val clip = e.clipData ?: return null
        return when (dropContent(types(e))) {
            DropContent.FILES -> {
                // The other app's grant for the drop's URIs, kept while this activity lives.
                try {
                    activity.requestDragAndDropPermissions(e)
                } catch (_: Exception) {
                    // Readable without it (our own provider, a file URI) or not at all: the upload says so.
                }
                val files = (0 until clip.itemCount).mapNotNull { i -> clip.getItemAt(i).uri }
                    .filter { it.scheme == "content" || it.scheme == "file" } // not-ui
                    .map { ContentUploadSource.of(activity, it) }
                if (files.isEmpty()) null else Dropped.Files(files)
            }
            DropContent.LINK -> {
                val texts = (0 until clip.itemCount).map { i ->
                    val item = clip.getItemAt(i)
                    item.text?.toString() ?: item.uri?.toString().orEmpty()
                }
                Dropped.Link(linkFromDrop("", texts.joinToString("\n")))
            }
            else -> null
        }
    }

    override fun transfer(payload: DragPayload, links: List<String>, label: String): DragAndDropTransferData =
        DragAndDropTransferData(
            clipData = ClipData.newPlainText(label, links.joinToString("\n")),
            localState = encodePayload(payload),
            flags = View.DRAG_FLAG_GLOBAL,
        )

    companion object {
        /** The web's data types of a drag (what [dropContent] reads): ours, "Files", "text/uri-list", "text/plain". */
        fun types(e: DragEvent): List<String> = buildList {
            if ((e.localState as? String)?.let { decodePayload(it) } != null) add(DRAG_TYPE)
            val d: ClipDescription = e.clipDescription ?: return@buildList
            val mimes = (0 until d.mimeTypeCount).map { d.getMimeType(it) }
            if (mimes.any { !it.startsWith("text/") }) add("Files") // not-ui
            if (ClipDescription.MIMETYPE_TEXT_URILIST in mimes) add("text/uri-list") // not-ui
            if (mimes.any { it == ClipDescription.MIMETYPE_TEXT_PLAIN || it == ClipDescription.MIMETYPE_TEXT_HTML }) add("text/plain") // not-ui
        }
    }
}

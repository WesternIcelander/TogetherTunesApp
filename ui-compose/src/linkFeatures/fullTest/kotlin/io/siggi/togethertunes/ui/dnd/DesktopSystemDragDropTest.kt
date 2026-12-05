package io.siggi.togethertunes.ui.dnd

import io.siggi.togethertunes.shared.upload.FileUploadSource
import io.siggi.togethertunes.shared.viewmodel.DragPayload
import io.siggi.togethertunes.shared.viewmodel.DragSource
import io.siggi.togethertunes.shared.viewmodel.DropContent
import io.siggi.togethertunes.shared.viewmodel.Dropped
import io.siggi.togethertunes.shared.viewmodel.encodePayload
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The desktop's system drags (AWT): what a drag from another app carries (files, links, ours coming back), what is
 * read at the drop, and what a drag going out offers other apps (the songs' links as text and as a URI list).
 */
class DesktopSystemDragDropTest {
    private class Fake(private val data: Map<DataFlavor, Any>) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = data.keys.toTypedArray()
        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = data.keys.any { it == flavor }
        override fun getTransferData(flavor: DataFlavor): Any = data.entries.firstOrNull { it.key == flavor }?.value ?: throw UnsupportedFlavorException(flavor)
    }

    private val payload = DragPayload.Items(DragSource.QUEUE, listOf("i1", "i2"), entryIds = listOf("e1", "e2"))

    @Test
    fun filesFromTheFileManagerAreUploadSources() {
        val dir = Files.createTempDirectory("tt-dnd").toFile()
        val song = dir.resolve("song.mp3").apply { writeBytes(ByteArray(5)) }
        val t = Fake(mapOf(DataFlavor.javaFileListFlavor to listOf(song, dir)))
        assertEquals(DropContent.FILES, DesktopSystemDragDrop.content(t))
        val d = assertIs<Dropped.Files>(DesktopSystemDragDrop.dropped(t))
        assertEquals(listOf("song.mp3"), d.files.map { it.name }, "folders are left out")
        assertEquals(5L, (d.files.single() as FileUploadSource).size)
        assertNull(DesktopSystemDragDrop.dropped(Fake(mapOf(DataFlavor.javaFileListFlavor to listOf(dir)))), "nothing but folders")
        dir.deleteRecursively()
    }

    @Test
    fun linksFromBrowsersAndPlainText() {
        val uri = Fake(mapOf(DesktopSystemDragDrop.URI_LIST to "# comment\r\nhttps://example.com/watch?v=x\r\n", DataFlavor.stringFlavor to "Some page"))
        assertEquals(DropContent.TEXT, DesktopSystemDragDrop.content(uri))
        assertEquals(Dropped.Text("https://example.com/watch?v=x"), DesktopSystemDragDrop.dropped(uri))
        val text = StringSelection("  https://example.com/a  ")
        assertEquals(DropContent.TEXT, DesktopSystemDragDrop.content(text))
        assertEquals(Dropped.Text("https://example.com/a"), DesktopSystemDragDrop.dropped(text))
        assertEquals(Dropped.Text(null), DesktopSystemDragDrop.dropped(StringSelection("just words")), "not a link: the queue says so")
        assertEquals(DropContent.NONE, DesktopSystemDragDrop.content(Fake(emptyMap())))
        assertNull(DesktopSystemDragDrop.dropped(Fake(emptyMap())))
    }

    @Test
    fun ourDragsGoOutAsLinksAndComeBackAsOurs() {
        val t = SongsTransferable(encodePayload(payload), listOf("https://tunes.example/items/i1", "https://tunes.example/items/i2"))
        assertEquals(DropContent.INTERNAL, DesktopSystemDragDrop.content(t))
        assertEquals(payload, DesktopSystemDragDrop.payload(t))
        assertEquals(Dropped.Internal(payload), DesktopSystemDragDrop.dropped(t))
        // what other apps read
        assertEquals("https://tunes.example/items/i1\nhttps://tunes.example/items/i2", t.getTransferData(DataFlavor.stringFlavor))
        assertEquals("https://tunes.example/items/i1\r\nhttps://tunes.example/items/i2\r\n", t.getTransferData(DesktopSystemDragDrop.URI_LIST))
        // another app that offers our type with something else in it isn't taken as ours
        assertNull(DesktopSystemDragDrop.payload(Fake(mapOf(DesktopSystemDragDrop.PAYLOAD to "{nope"))))
    }
}

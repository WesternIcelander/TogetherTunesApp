package io.siggi.togethertunes.shared.offline

/**
 * An in-memory [MediaFileSystem] for the media store's tests: folders must exist before files go in them (as on a real
 * file system), files have holes (only written 4 KiB pages take space), the volume has [capacity] bytes, and renames
 * between [volumes] fail as across volumes (the caller copies). Files can be deleted or changed behind the app's back.
 */
internal class FakeMediaFileSystem(var capacity: Long = 1L shl 40, private val volumes: List<String> = emptyList()) : MediaFileSystem {
    class Node(var length: Long) {
        val pages = HashMap<Long, ByteArray>()
    }

    val dirs = hashSetOf("/")
    val nodes = HashMap<String, Node>()
    var renames = 0
    var copies = 0

    /** The bytes the files take (written pages only). */
    val used: Long get() = nodes.values.sumOf { it.pages.size.toLong() * PAGE }

    private fun norm(path: String): String = if (path.length > 1) path.trimEnd('/') else path

    private fun parent(path: String): String = norm(path).let { p -> p.substring(0, p.lastIndexOf('/')).ifEmpty { "/" } }

    private fun volumeOf(path: String): String? = volumes.firstOrNull { path.startsWith("$it/") || path == it }

    private fun needParent(path: String) {
        if (parent(path) !in dirs) throw MediaFileException("no folder for $path")
    }

    override fun exists(path: String): Boolean = norm(path).let { it in dirs || it in nodes }

    override fun isDirectory(path: String): Boolean = norm(path) in dirs

    override fun size(path: String): Long = nodes[norm(path)]?.length ?: -1

    override fun list(path: String): List<String> {
        val p = norm(path)
        if (p !in dirs) return emptyList()
        val prefix = if (p == "/") "/" else "$p/"
        return (dirs.asSequence() + nodes.keys.asSequence())
            .filter { it != p && it.startsWith(prefix) && '/' !in it.substring(prefix.length) }
            .map { it.substring(prefix.length) }
            .sorted().toList()
    }

    override fun createDirectories(path: String) {
        var p = norm(path)
        if (p in nodes) throw MediaFileException("a file is there")
        val made = ArrayList<String>()
        while (p != "/" && p !in dirs) {
            made += p
            p = parent(p)
        }
        dirs.addAll(made)
    }

    override fun delete(path: String): Boolean {
        val p = norm(path)
        if (nodes.remove(p) != null) return true
        if (p in dirs && list(p).isEmpty() && p != "/") return dirs.remove(p)
        return false
    }

    override fun rename(from: String, to: String): Boolean {
        val f = norm(from)
        val t = norm(to)
        if (volumeOf(f) != volumeOf(t)) return false
        val node = nodes[f] ?: throw MediaFileException("no file $from")
        needParent(t)
        nodes.remove(f)
        nodes[t] = node
        renames++
        return true
    }

    override fun copy(from: String, to: String) {
        val node = nodes[norm(from)] ?: throw MediaFileException("no file $from")
        needParent(to)
        val copy = Node(node.length)
        for ((k, v) in node.pages) copy.pages[k] = v.copyOf()
        nodes[norm(to)] = copy
        copies++
    }

    override fun createSparse(path: String, length: Long) {
        if (exists(path)) throw MediaFileException("exists")
        needParent(path)
        nodes[norm(path)] = Node(length)
    }

    override fun open(path: String): MediaFileHandle {
        val p = norm(path)
        if (p !in nodes) throw MediaFileException("no file $path")
        return object : MediaFileHandle {
            // A file deleted behind the app's back while open stays readable through the handle, as on POSIX.
            val node = nodes.getValue(p)

            override fun write(position: Long, data: ByteArray, offset: Int, length: Int) {
                if (used + length > capacity) throw MediaFileException("disk full")
                putBytes(node, position, data, offset, length)
                if (position + length > node.length) node.length = position + length
            }

            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                val n = maxOf(0L, minOf(length.toLong(), node.length - position)).toInt()
                getBytes(node, position, buffer, offset, n)
                return n
            }

            override fun close() = Unit
        }
    }

    override fun readBytes(path: String): ByteArray? {
        val node = nodes[norm(path)] ?: return null
        return ByteArray(node.length.toInt()).also { getBytes(node, 0, it, 0, it.size) }
    }

    override fun writeBytesAtomically(path: String, bytes: ByteArray) {
        needParent(path)
        val node = Node(bytes.size.toLong())
        putBytes(node, 0, bytes, 0, bytes.size)
        nodes[norm(path)] = node
    }

    override fun freeSpace(path: String): Long = capacity - used

    /** The bytes of the file at [path] (for checks). */
    fun bytes(path: String): ByteArray = readBytes(path) ?: error("no file $path")

    /** Puts a file at [path] with [bytes], making its folders (for setting up a test). */
    fun put(path: String, bytes: ByteArray) {
        createDirectories(parent(path))
        writeBytesAtomically(path, bytes)
    }

    /** Every file and folder under [path]. */
    fun under(path: String): List<String> = (dirs + nodes.keys).filter { it.startsWith(norm(path) + "/") }.sorted()

    private fun putBytes(node: Node, position: Long, data: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val at = position + done
            val inPage = (at % PAGE).toInt()
            val n = minOf(PAGE - inPage, length - done)
            data.copyInto(node.pages.getOrPut(at / PAGE) { ByteArray(PAGE) }, inPage, offset + done, offset + done + n)
            done += n
        }
    }

    private fun getBytes(node: Node, position: Long, buffer: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val at = position + done
            val inPage = (at % PAGE).toInt()
            val n = minOf(PAGE - inPage, length - done)
            val page = node.pages[at / PAGE]
            if (page != null) page.copyInto(buffer, offset + done, inPage, inPage + n) else buffer.fill(0, offset + done, offset + done + n)
            done += n
        }
    }

    companion object {
        const val PAGE = 4096
    }
}

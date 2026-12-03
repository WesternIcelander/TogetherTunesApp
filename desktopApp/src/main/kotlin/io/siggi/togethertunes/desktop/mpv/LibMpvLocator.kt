package io.siggi.togethertunes.desktop.mpv

import com.sun.jna.Native
import java.io.File

/**
 * Finds and loads libmpv (client API 2.x). Where it is looked for, in order:
 *
 * 1. An explicit path: the system property `togethertunes.libmpv` or the environment variable
 *    `TOGETHERTUNES_LIBMPV` (a file, or a folder that holds the library). For testing other builds.
 * 2. Next to the app (bundled; A11): the jpackage resources folder (system property `compose.application.resources.dir`,
 *    set by Compose Desktop's packaging) and the folder of the app's jar, so the Windows and Linux installers ship
 *    `libmpv-2.dll` / `libmpv.so.2` and never depend on what is installed.
 * 3. macOS development: Homebrew (`brew install mpv`), `/opt/homebrew/lib` on Apple silicon and `/usr/local/lib` on Intel.
 *    The JVM doesn't search Homebrew's folders by itself.
 * 4. The system's own search (`jna.library.path`, then the OS loader): a distribution's `libmpv.so.2` on Linux
 *    (`libmpv2` / `mpv-libs`), or `libmpv-2.dll` on the `PATH` on Windows.
 */
object LibMpvLocator {
    enum class Os { MAC, LINUX, WINDOWS }

    val currentOs: Os
        get() {
            val name = System.getProperty("os.name").lowercase()
            return when {
                name.startsWith("mac") || name.startsWith("darwin") -> Os.MAC
                name.startsWith("windows") -> Os.WINDOWS
                else -> Os.LINUX
            }
        }

    /** File names of the libmpv 2.x library on [os], most specific first. */
    fun fileNames(os: Os): List<String> = when (os) {
        Os.MAC -> listOf("libmpv.2.dylib", "libmpv.dylib")
        Os.LINUX -> listOf("libmpv.so.2", "libmpv.so")
        Os.WINDOWS -> listOf("libmpv-2.dll", "mpv-2.dll", "mpv-1.dll")
    }

    /**
     * The candidates to try, in order: absolute paths first (from [explicit], [bundledDirs], then Homebrew on macOS),
     * then bare names for the system's own search.
     */
    fun candidates(os: Os, explicit: String?, bundledDirs: List<String>): List<String> {
        val names = fileNames(os)
        val out = mutableListOf<String>()
        if (!explicit.isNullOrBlank()) {
            val f = File(explicit)
            if (f.isDirectory) names.forEach { out += File(f, it).path } else out += f.path
        }
        for (dir in bundledDirs) names.forEach { out += File(dir, it).path }
        if (os == Os.MAC) {
            for (dir in listOf("/opt/homebrew/lib", "/usr/local/lib")) names.forEach { out += "$dir/$it" }
        }
        // JNA's own search: "mpv" maps to libmpv.dylib / libmpv.so / mpv.dll, so the versioned names go first.
        out += names
        out += "mpv"
        return out.distinct()
    }

    private fun bundledDirs(): List<String> {
        val dirs = mutableListOf<String>()
        System.getProperty("compose.application.resources.dir")?.let { dirs += it }
        runCatching {
            val jar = File(LibMpvLocator::class.java.protectionDomain.codeSource.location.toURI())
            if (jar.isFile) jar.parentFile?.let { dirs += it.path }
        }
        return dirs
    }

    /** The result of [load]: the library and where it came from. */
    class Loaded(val lib: LibMpv, val source: String, val apiVersion: Long) {
        val apiMajor: Long get() = apiVersion shr 16
        val apiMinor: Long get() = apiVersion and 0xffff
    }

    @Volatile private var cached: Loaded? = null

    /**
     * Why loading [candidate] failed, for [load]'s error: the first line of JNA's reason (JNA's message starts with
     * "Unable to load library '…':" and puts the OS loader's reasons on the following lines, e.g. "The specified module
     * could not be found." on Windows or dlerror's "libva.so.2: cannot open shared object file" on Linux). An
     * [existing] file that doesn't load is marked as such, so a missing dependency (Windows says "could not be found"
     * for those too) isn't read as a missing libmpv.
     */
    fun describeFailure(candidate: String, message: String?, existing: Boolean): String {
        val lines = message.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val reason = lines.firstOrNull { !it.startsWith("Unable to load library") } ?: lines.firstOrNull()
        val parts = listOfNotNull(if (existing) "exists" else null, reason)
        return if (parts.isEmpty()) candidate else "$candidate (${parts.joinToString(": ")})"
    }

    /**
     * Loads libmpv once per process, or throws [UnsatisfiedLinkError] listing what was tried and why each failed
     * ("libmpv not found" only when none of the candidates was a file that exists).
     */
    @Synchronized
    fun load(): Loaded {
        cached?.let { return it }
        val explicit = System.getProperty("togethertunes.libmpv") ?: System.getenv("TOGETHERTUNES_LIBMPV")
        val tried = mutableListOf<String>()
        var anyExisted = false
        for (candidate in candidates(currentOs, explicit, bundledDirs())) {
            val absolute = File(candidate).isAbsolute
            if (absolute && !File(candidate).exists()) continue
            try {
                val lib = Native.load(candidate, LibMpv::class.java)
                val version = lib.mpv_client_api_version().toLong()
                if (version shr 16 != LibMpv.API_MAJOR.toLong()) {
                    tried += "$candidate (client API ${version shr 16}.${version and 0xffff}, need ${LibMpv.API_MAJOR}.x)"
                    continue
                }
                return Loaded(lib, candidate, version).also { cached = it }
            } catch (e: UnsatisfiedLinkError) {
                anyExisted = anyExisted || absolute
                tried += describeFailure(candidate, e.message, existing = absolute)
            }
        }
        val what = if (anyExisted) "libmpv couldn't be loaded" else "libmpv not found" // not-ui
        throw UnsatisfiedLinkError("$what; tried: ${tried.joinToString("; ")}") // not-ui
    }

    /** Like [load], but null when libmpv isn't available. */
    fun loadOrNull(): Loaded? = try {
        load()
    } catch (e: UnsatisfiedLinkError) {
        null
    }
}

package io.siggi.togethertunes.buildlogic.notices

/** A NOTICE or licence file found inside a library's jar (e.g. `META-INF/NOTICE`). */
data class EmbeddedNotice(val library: String, val path: String, val text: String)

/**
 * Writes THIRD-PARTY-NOTICES: the header, the hand-written sections, every library with its licence, the notices
 * found inside the libraries, and each licence's full text once. Plain text, so every platform shows it as it is.
 */
object NoticesRenderer {
    class UnknownLicenseException(message: String) : Exception(message)

    /**
     * [overrides] maps `group:artifact` or `group:*` to SPDX ids (comma-separated) for libraries whose POM names no
     * licence or one [Licenses.spdx] doesn't recognise. Throws [UnknownLicenseException] listing every library
     * left without a known licence.
     */
    fun render(
        title: String,
        header: String,
        /** Hand-written sections (bundled native code, the runtime), each as it is. */
        sections: List<String>,
        /** Licences the sections need (their texts are added with the libraries'). */
        sectionLicenses: List<String>,
        libraries: List<Library>,
        notices: List<EmbeddedNotice>,
        overrides: Map<String, String>,
    ): String {
        val resolved = libraries.distinctBy { it.id + ":" + it.version }.map { lib -> lib to licensesOf(lib, overrides) }
        val unknown = resolved.filter { it.second == null }
        if (unknown.isNotEmpty()) {
            throw UnknownLicenseException(
                "Third-party notices: no known licence for " + unknown.joinToString("; ") { (lib, _) ->
                    "${lib.id}:${lib.version} (POM says: ${lib.licenses.joinToString { "${it.name} <${it.url}>" }.ifEmpty { "nothing" }})"
                } + ". Check the library's licence and add it to Licenses.spdx or to the module's thirdPartyNotices overrides.",
            )
        }
        val out = StringBuilder()
        fun line(s: String = "") { out.append(s).append('\n') }
        line(title)
        line("=".repeat(title.length))
        line()
        line(header.trim())
        line()
        for (s in sections.filter { it.isNotBlank() }) {
            line(s.trim())
            line()
        }
        if (resolved.isNotEmpty()) {
            heading(out, "Libraries")
            line("Each library's licence is given by its SPDX identifier; the full texts are at the end of this file.")
            line("Where a library offers more than one licence, all are named.")
            line()
            val byGroup = resolved.groupBy { (lib, ids) -> lib.group to ids!! }.toSortedMap(compareBy({ it.first }, { it.second.joinToString() }))
            for ((key, libs) in byGroup) {
                val (group, ids) = key
                line("$group (${ids.joinToString(" / ")})")
                val urls = libs.mapNotNull { it.first.url }.distinct()
                val orgs = libs.mapNotNull { it.first.organization }.distinct()
                if (orgs.isNotEmpty()) line("  By ${orgs.joinToString(", ")}")
                if (urls.isNotEmpty()) line("  ${urls.take(3).joinToString(", ")}")
                line("  " + libs.map { it.first }.sortedBy { it.artifact }.joinToString(", ") { "${it.artifact} ${it.version}" })
                line()
            }
        }
        val distinctNotices = notices.groupBy { normalise(it.text) }.values.map { same ->
            same.first().copy(library = same.map { it.library }.distinct().sorted().joinToString(", "))
        }.sortedBy { it.library }
        if (distinctNotices.isNotEmpty()) {
            heading(out, "Notices included in the libraries")
            for (n in distinctNotices) {
                line("--- ${n.library} (${n.path}) ---")
                line(n.text.trim())
                line()
            }
        }
        val used = (sectionLicenses + resolved.flatMap { it.second!! }).toSortedSet(compareBy { Licenses.KNOWN.indexOf(it) })
        heading(out, "Licence texts")
        for (id in used) {
            line("--- $id ---")
            line(Licenses.text(id))
            line()
        }
        return out.toString().trimEnd() + "\n"
    }

    /** The SPDX ids of [lib]'s licences (an override first), or null when one isn't known. */
    fun licensesOf(lib: Library, overrides: Map<String, String>): List<String>? {
        val override = overrides[lib.id] ?: overrides["${lib.group}:*"]
        if (override != null) return override.split(",").map { it.trim() }.onEach {
            require(it in Licenses.KNOWN) { "Override for ${lib.id}: unknown licence $it (known: ${Licenses.KNOWN})" }
        }
        if (lib.licenses.isEmpty()) return null
        val ids = lib.licenses.map { Licenses.spdx(it.name, it.url) }
        if (ids.any { it == null }) return null
        return ids.filterNotNull().distinct()
    }

    /**
     * Whether a file found in a jar is worth including: NOTICE files always; licence files only when they aren't just
     * a licence whose text is included anyway (they then carry copyright lines, e.g. an MIT licence).
     */
    fun isWorthIncluding(path: String, text: String): Boolean {
        val name = path.substringAfterLast('/').uppercase()
        if (text.isBlank()) return false
        if (name.startsWith("NOTICE")) return true
        val t = normalise(text)
        return !(t.contains("apache license") && t.contains("version 2.0") && t.contains("terms and conditions")) &&
            !(t.contains("eclipse public license") && t.contains("terms and conditions")) &&
            !(t.contains("gnu lesser general public license") && t.contains("terms and conditions")) &&
            !(t.contains("gnu general public license") && t.contains("terms and conditions"))
    }

    /** Is this jar entry a notice or licence file (at the top or under META-INF, any extension)? */
    fun isNoticePath(path: String): Boolean {
        val p = path.lowercase()
        if (p.endsWith(".class") || p.endsWith("/")) return false
        if (!p.startsWith("meta-inf/") && p.contains('/')) return false
        val base = p.substringAfterLast('/').substringBefore('.')
        return base in setOf("notice", "license", "licence", "copying", "third-party-notices", "thirdpartynotices")
    }

    private fun normalise(s: String) = s.lowercase().replace(Regex("\\s+"), " ").trim()

    private fun heading(out: StringBuilder, title: String) {
        out.append(title).append('\n').append("-".repeat(title.length)).append("\n\n")
    }
}

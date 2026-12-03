package io.siggi.togethertunes.buildlogic.notices

/**
 * The licences the third-party notices know: a POM's `<license>` name / URL mapped to an SPDX id, and the full text of
 * each (`resources/…/notices/licenses/<id>.txt`, from SPDX's license-list-data). A dependency whose licence isn't
 * recognised fails the build, so a new library's licence is always looked at (and added here or overridden in the
 * module's `thirdPartyNotices`).
 */
object Licenses {
    /** Every id with a text in the resources. */
    val KNOWN: List<String> = listOf(
        "Apache-2.0", "MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC", "Zlib", "BSL-1.0",
        "EPL-1.0", "EPL-2.0", "LGPL-2.1-or-later", "GPL-2.0-or-later", "GPL-3.0-or-later",
        // Only for the hand-written sections (Skia's third-party code in skiko's native library).
        "Unicode-3.0", "FTL", "libpng-2.0", "IJG",
    )

    /** The licence's full text. */
    fun text(id: String): String {
        require(id in KNOWN) { "No text for the licence $id" }
        val stream = Licenses::class.java.getResourceAsStream("licenses/$id.txt")
            ?: error("The licence text licenses/$id.txt is missing from build-logic's resources")
        return stream.use { it.readBytes().decodeToString() }.trimEnd()
    }

    /** The SPDX id for a POM's licence, or null when it isn't recognised. */
    fun spdx(name: String?, url: String?): String? {
        val n = name.orEmpty().trim().lowercase()
        val u = url.orEmpty().trim().lowercase().removeSuffix("/").removeSuffix(".txt").removeSuffix(".html").removeSuffix(".php")
        if (n in KNOWN.map { it.lowercase() }) return KNOWN.first { it.lowercase() == n }
        fun nameHas(vararg words: String) = words.all { n.contains(it) }
        fun urlHas(part: String) = u.contains(part)
        return when {
            urlHas("apache.org/licenses/license-2.0") || nameHas("apache") && (nameHas("2.0") || nameHas("v2") || nameHas("version 2")) ->
                "Apache-2.0"
            Regex("\\bmit\\b").containsMatchIn(n) || urlHas("opensource.org/licenses/mit") || urlHas("opensource.org/license/mit") ->
                "MIT"
            nameHas("eclipse public license") && (nameHas("2.0") || nameHas("v2")) || urlHas("eclipse.org/legal/epl-2.0") -> "EPL-2.0"
            nameHas("eclipse public license") && (nameHas("1.0") || nameHas("v1")) || urlHas("eclipse.org/legal/epl-v10") -> "EPL-1.0"
            nameHas("lgpl") && nameHas("2.1") || nameHas("lesser general public license") && nameHas("2.1") ||
                urlHas("gnu.org/licenses/old-licenses/lgpl-2.1") -> "LGPL-2.1-or-later"
            nameHas("bsd") && (nameHas("3") || nameHas("new") || nameHas("revised")) || urlHas("opensource.org/licenses/bsd-3-clause") ->
                "BSD-3-Clause"
            nameHas("bsd") && (nameHas("2") || nameHas("simplified")) || urlHas("opensource.org/licenses/bsd-2-clause") -> "BSD-2-Clause"
            nameHas("boost software license") -> "BSL-1.0"
            n == "isc" || nameHas("isc license") -> "ISC"
            n == "zlib" || nameHas("zlib license") -> "Zlib"
            else -> null
        }
    }
}

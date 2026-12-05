package io.siggi.togethertunes.buildlogic.uistrings

import java.nio.charset.Charset

/** A service name found in a UI string. [path] is relative to the repository root. */
data class Finding(val path: String, val line: Int, val name: String, val text: String) {
    override fun toString(): String {
        val shown = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 100) it.take(97) + "..." else it }
        return "$path:$line: \"$name\" in UI string \"$shown\""
    }
}

/**
 * Finds online service names in the app's own UI strings (CLAUDE.md; PLAN.md A0).
 *
 * Scanned, outside build output and test source sets:
 * - String resources anywhere in the app modules: Android and Compose resources (`.xml` in a
 *   `values*` folder: `<string>` and `<item>` texts), Apple `.xcstrings`, `.strings` and
 *   `.stringsdict`.
 * - String literals in UI code: `.kt` / `.java` in `ui-compose/`, `androidApp/` and `desktopApp/`,
 *   `.swift` in `apple/`, and in `shared/` only the view models (files in a `viewmodel` or
 *   `viewmodels` package folder, or named `*ViewModel.kt`). The rest of `shared/` (API models,
 *   network code) isn't scanned, and neither are comments.
 *
 * A code literal that never reaches the UI is exempted by a `// not-ui` comment on its line. A
 * `// ui-allow: Discord` comment lets that line's literal name Discord, only in a file whose name
 * contains "Discord" ([ServiceNames.allowedIn]; the Discord status, PLAN.md A9).
 */
object UiStringScanner {
    /** Top-level folders of the app's code. Nothing outside them is scanned. */
    val APP_DIRS = listOf("shared", "ui-compose", "androidApp", "desktopApp", "apple")

    private val UI_CODE_DIRS = setOf("ui-compose", "androidApp", "desktopApp")

    /** File extensions the scanner may look at (used to narrow the task's inputs). */
    val EXTENSIONS = listOf("kt", "java", "swift", "xml", "xcstrings", "strings", "stringsdict")

    private val SKIPPED_DIRS = setOf("build", ".gradle", ".kotlin", ".idea", "DerivedData", "node_modules", "Pods", ".build")

    enum class Kind { RESOURCE_XML, XCSTRINGS, STRINGS, STRINGSDICT, KOTLIN, JAVA, SWIFT }

    /** What kind of UI string source [path] (relative, `/`-separated) is, or null when it isn't scanned. */
    fun classify(path: String): Kind? {
        val segs = path.split('/').filter { it.isNotEmpty() }
        if (segs.size < 2 || segs[0] !in APP_DIRS) return null
        val dirs = segs.dropLast(1)
        if (dirs.any { it in SKIPPED_DIRS || it.endsWith(".xcodeproj") || it.endsWith(".xcworkspace") }) return null
        if (isTestPath(dirs)) return null
        val name = segs.last()
        val ext = name.substringAfterLast('.', "")
        val top = segs[0]
        return when (ext) {
            "xcstrings" -> Kind.XCSTRINGS
            "strings" -> Kind.STRINGS
            "stringsdict" -> Kind.STRINGSDICT
            "xml" -> if (dirs.last().startsWith("values")) Kind.RESOURCE_XML else null
            "kt", "java" -> {
                val kind = if (ext == "kt") Kind.KOTLIN else Kind.JAVA
                when {
                    top in UI_CODE_DIRS -> kind
                    top == "shared" && isViewModel(dirs, name) -> kind
                    else -> null
                }
            }
            "swift" -> if (top == "apple") Kind.SWIFT else null
            else -> null
        }
    }

    private fun isTestPath(dirs: List<String>): Boolean =
        dirs.zipWithNext().any { (a, b) -> a == "src" && b.contains("test", ignoreCase = true) } ||
            // The link features' test source sets (src/linkFeatures/fullTest/, PLAN.md A12).
            dirs.zipWithNext().any { (a, b) -> a == "linkFeatures" && b.contains("test", ignoreCase = true) } ||
            dirs.any { it.endsWith("Tests") }

    private fun isViewModel(dirs: List<String>, name: String): Boolean =
        dirs.any { it.equals("viewmodel", ignoreCase = true) || it.equals("viewmodels", ignoreCase = true) } ||
            name.substringBeforeLast('.').endsWith("ViewModel")

    /** Decodes a file, honouring a UTF-8 or UTF-16 byte order mark (Apple `.strings` may be UTF-16). */
    fun decode(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
            String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        else -> String(bytes, Charset.forName("UTF-8"))
    }

    fun scan(path: String, bytes: ByteArray): List<Finding> = scan(path, decode(bytes))

    /** The findings in one file; empty when the file isn't scanned. */
    fun scan(path: String, content: String): List<Finding> {
        val kind = classify(path) ?: return emptyList()
        val strings: List<Pair<Int, String>> = when (kind) {
            Kind.RESOURCE_XML, Kind.STRINGSDICT -> xmlStrings(content)
            Kind.XCSTRINGS -> xcstrings(path, content)
            Kind.STRINGS -> CodeLexer(content, Language.JAVA).lex().literals.map { it.line to it.text }
            Kind.KOTLIN, Kind.JAVA, Kind.SWIFT -> {
                val language = when (kind) {
                    Kind.KOTLIN -> Language.KOTLIN
                    Kind.JAVA -> Language.JAVA
                    else -> Language.SWIFT
                }
                val result = CodeLexer(content, language).lex()
                val fileName = path.substringAfterLast('/')
                return result.literals
                    .filter { it.line !in result.notUiLines && it.endLine !in result.notUiLines }
                    .flatMap { lit ->
                        // `// ui-allow: Name` on the literal's first or last line, honoured only in that feature's files.
                        val allowed = (result.uiAllow[lit.line].orEmpty() + result.uiAllow[lit.endLine].orEmpty())
                            .filter { ServiceNames.allowedIn(it, fileName) }
                        ServiceNames.findIn(lit.text)
                            .filter { found -> allowed.none { it.equals(found, ignoreCase = true) } }
                            .map { Finding(path, lit.line, it, lit.text) }
                    }
            }
        }
        return strings.flatMap { (line, text) -> ServiceNames.findIn(text).map { Finding(path, line, it, text) } }
    }

    private val XML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val XML_STRING = Regex("<(string|item)(?=[\\s>/])[^>]*?(?<!/)>(.*?)</\\1\\s*>", RegexOption.DOT_MATCHES_ALL)

    /** The texts of `<string>` and `<item>` elements, with their lines; comments and attributes are skipped. */
    private fun xmlStrings(content: String): List<Pair<Int, String>> {
        // Blank out comments but keep their line breaks, so lines stay right.
        val text = XML_COMMENT.replace(content) { m -> m.value.replace(Regex("[^\n]"), " ") }
        return XML_STRING.findAll(text).map { m ->
            val line = 1 + text.substring(0, m.range.first).count { it == '\n' }
            val body = m.groupValues[2]
                .replace("<![CDATA[", "").replace("]]>", "")
                .replace(Regex("<[^>]*>"), " ")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&amp;", "&")
            line to body
        }.toList()
    }

    /**
     * An `.xcstrings` catalog: every `stringUnit` value in every language, and the key itself when
     * the source language has no value of its own (then the key is the text shown).
     */
    private fun xcstrings(path: String, content: String): List<Pair<Int, String>> {
        val root = try {
            MiniJson(content).parse()
        } catch (e: RuntimeException) {
            throw IllegalArgumentException("$path: not a valid string catalog: ${e.message}", e)
        }
        val out = ArrayList<Pair<Int, String>>()
        val rootMap = root as? Map<*, *> ?: return out
        val sourceLanguage = (rootMap.field("sourceLanguage") as? JStr)?.value ?: "en"
        val strings = rootMap.field("strings") as? Map<*, *> ?: return out
        for ((key, entry) in strings) {
            key as JStr
            val localizations = (entry as? Map<*, *>)?.field("localizations") as? Map<*, *>
            val values = ArrayList<JStr>()
            localizations?.values?.forEach { collectValues(it, values) }
            val sourceValues = ArrayList<JStr>()
            localizations?.field(sourceLanguage)?.let { collectValues(it, sourceValues) }
            if (sourceValues.isEmpty()) out += key.line to key.value
            values.forEach { out += it.line to it.value }
        }
        return out
    }

    private fun Map<*, *>.field(name: String): Any? = entries.firstOrNull { (it.key as? JStr)?.value == name }?.value

    private fun collectValues(node: Any?, out: MutableList<JStr>) {
        when (node) {
            is Map<*, *> -> {
                (node.field("stringUnit") as? Map<*, *>)?.field("value")?.let { if (it is JStr) out += it }
                node.forEach { (k, v) -> if ((k as? JStr)?.value != "stringUnit") collectValues(v, out) }
            }
            is List<*> -> node.forEach { collectValues(it, out) }
        }
    }
}

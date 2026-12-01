package io.siggi.togethertunes.buildlogic.uistrings

/** A string literal's text (without interpolated code) and the lines it starts and ends on. */
data class Literal(val line: Int, val endLine: Int, val text: String)

/** [uiAllow]: the names each line's `// ui-allow: A, B` comment names. */
class LexResult(val literals: List<Literal>, val notUiLines: Set<Int>, val uiAllow: Map<Int, Set<String>> = emptyMap())

enum class Language { KOTLIN, JAVA, SWIFT }

/**
 * A small lexer that finds the string literals in Kotlin, Java or Swift source and skips comments.
 *
 * It understands nested block comments, escapes, Kotlin `"""` raw strings and `$name` / `${…}`
 * templates, Java text blocks, Swift `"""` multi-line strings, `#"…"#` raw strings and `\(…)`
 * interpolation, and character literals. Interpolated code is lexed as code (its own literals are
 * reported separately) and left out of the surrounding literal's text, so `"${item.youtubeUrl}"`
 * isn't UI text.
 *
 * Lines with a `// not-ui` comment are collected in [LexResult.notUiLines], and the names of a
 * `// ui-allow: Name, Other` comment in [LexResult.uiAllow].
 */
class CodeLexer(private val src: String, private val language: Language) {
    private var i = 0
    private var line = 1
    private val literals = mutableListOf<Literal>()
    private val notUi = mutableSetOf<Int>()
    private val uiAllow = mutableMapOf<Int, MutableSet<String>>()

    fun lex(): LexResult {
        code(closer = null)
        return LexResult(literals, notUi, uiAllow)
    }

    private fun at(s: String, pos: Int = i) = src.startsWith(s, pos)

    /** Lexes code until [closer] at nesting depth 0 (consumed), or to the end of the input. */
    private fun code(closer: Char?) {
        val opener = when (closer) {
            '}' -> '{'
            ')' -> '('
            else -> null
        }
        var depth = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c == '\n' -> { line++; i++ }
                at("//") -> lineComment()
                at("/*") -> blockComment()
                c == '"' -> string(hashes = 0)
                language == Language.SWIFT && c == '#' && rawStringHashes() > 0 -> string(rawStringHashes())
                language != Language.SWIFT && c == '\'' -> charLiteral()
                language == Language.KOTLIN && c == '`' -> backtickName()
                closer != null && c == closer && depth == 0 -> { i++; return }
                opener != null && c == opener -> { depth++; i++ }
                closer != null && c == closer -> { depth--; i++ }
                else -> i++
            }
        }
    }

    private fun lineComment() {
        val end = src.indexOf('\n', i).let { if (it < 0) src.length else it }
        val text = src.substring(i + 2, end).trim()
        if (text.startsWith("not-ui")) notUi += line
        if (text.startsWith("ui-allow:")) {
            text.removePrefix("ui-allow:").split(',').map { it.trim() }.filter { it.isNotEmpty() }
                .forEach { uiAllow.getOrPut(line) { mutableSetOf() } += it }
        }
        i = end
    }

    private fun blockComment() {
        var depth = 0
        while (i < src.length) {
            when {
                at("/*") -> { depth++; i += 2 }
                at("*/") -> { depth--; i += 2; if (depth == 0) return }
                else -> { if (src[i] == '\n') line++; i++ }
            }
        }
    }

    private fun charLiteral() {
        i++
        while (i < src.length && src[i] != '\'' && src[i] != '\n') {
            i += if (src[i] == '\\') 2 else 1
        }
        if (i < src.length && src[i] == '\'') i++
    }

    private fun backtickName() {
        val end = src.indexOf('`', i + 1)
        val nl = src.indexOf('\n', i + 1)
        i = if (end < 0 || (nl in 0 until end)) i + 1 else end + 1
    }

    /** The number of `#` before a `"` at the current position (Swift raw strings), or 0. */
    private fun rawStringHashes(): Int {
        var j = i
        while (j < src.length && src[j] == '#') j++
        return if (j < src.length && src[j] == '"') j - i else 0
    }

    private fun closesWith(pos: Int, hashes: Int): Boolean {
        for (k in 0 until hashes) if (pos + k >= src.length || src[pos + k] != '#') return false
        return true
    }

    private fun string(hashes: Int) {
        val startLine = line
        i += hashes
        val triple = at("\"\"\"")
        i += if (triple) 3 else 1
        val text = StringBuilder()
        val kotlinRaw = language == Language.KOTLIN && triple
        while (i < src.length) {
            val c = src[i]
            if (triple && at("\"\"\"") && closesWith(i + 3, hashes)) {
                // Kotlin: quotes right before the closing """ belong to the string ("""a"""" is `a"`).
                if (kotlinRaw) while (at("\"\"\"\"")) { text.append('"'); i++ }
                i += 3 + hashes
                break
            }
            if (!triple && c == '"' && closesWith(i + 1, hashes)) {
                i += 1 + hashes
                break
            }
            if (!triple && c == '\n') break // unterminated; keep going as code
            if (c == '\\' && !kotlinRaw && closesWith(i + 1, hashes)) {
                val j = i + 1 + hashes
                if (j >= src.length) { i = j; break }
                if (language == Language.SWIFT && src[j] == '(') {
                    i = j + 1
                    text.append(' ')
                    code(closer = ')')
                    continue
                }
                val e = src[j]
                if (e == '\n') line++
                text.append(
                    when (e) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        else -> e
                    },
                )
                i = j + 1
                continue
            }
            if (language == Language.KOTLIN && c == '$' && i + 1 < src.length) {
                val n = src[i + 1]
                if (n == '{') {
                    i += 2
                    text.append(' ')
                    code(closer = '}')
                    continue
                }
                if (n.isLetter() || n == '_') {
                    i++
                    while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    text.append(' ')
                    continue
                }
            }
            if (c == '\n') line++
            text.append(c)
            i++
        }
        literals += Literal(startLine, line, text.toString())
    }
}

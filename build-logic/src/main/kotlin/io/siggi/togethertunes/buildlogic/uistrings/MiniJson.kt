package io.siggi.togethertunes.buildlogic.uistrings

/** A JSON string with the line it starts on. */
data class JStr(val value: String, val line: Int)

/**
 * A minimal JSON parser for `.xcstrings` catalogs: objects become `Map<JStr, Any?>` (keys keep
 * their line), strings become [JStr], arrays `List<Any?>`; numbers, booleans and null are skipped
 * as `null`/raw values. Throws [IllegalArgumentException] on malformed input.
 */
class MiniJson(private val src: String) {
    private var i = 0
    private var line = 1

    fun parse(): Any? {
        val v = value()
        ws()
        require(i == src.length) { "Trailing data at line $line" }
        return v
    }

    private fun ws() {
        while (i < src.length && src[i].isWhitespace()) {
            if (src[i] == '\n') line++
            i++
        }
    }

    private fun value(): Any? {
        ws()
        require(i < src.length) { "Unexpected end of JSON" }
        return when (src[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            else -> literal()
        }
    }

    private fun obj(): Map<JStr, Any?> {
        val map = LinkedHashMap<JStr, Any?>()
        i++
        ws()
        if (src.getOrNull(i) == '}') { i++; return map }
        while (true) {
            ws()
            require(src.getOrNull(i) == '"') { "Expected a key at line $line" }
            val key = str()
            ws()
            require(src.getOrNull(i) == ':') { "Expected ':' at line $line" }
            i++
            map[key] = value()
            ws()
            when (src.getOrNull(i)) {
                ',' -> i++
                '}' -> { i++; return map }
                else -> throw IllegalArgumentException("Expected ',' or '}' at line $line")
            }
        }
    }

    private fun arr(): List<Any?> {
        val list = ArrayList<Any?>()
        i++
        ws()
        if (src.getOrNull(i) == ']') { i++; return list }
        while (true) {
            list += value()
            ws()
            when (src.getOrNull(i)) {
                ',' -> i++
                ']' -> { i++; return list }
                else -> throw IllegalArgumentException("Expected ',' or ']' at line $line")
            }
        }
    }

    private fun str(): JStr {
        val startLine = line
        i++
        val sb = StringBuilder()
        while (true) {
            require(i < src.length) { "Unterminated string at line $startLine" }
            val c = src[i++]
            when (c) {
                '"' -> return JStr(sb.toString(), startLine)
                '\\' -> {
                    val e = src[i++]
                    when (e) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> { sb.append(src.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> sb.append(e)
                    }
                }
                '\n' -> { line++; sb.append(c) }
                else -> sb.append(c)
            }
        }
    }

    private fun literal(): Any? {
        val start = i
        while (i < src.length && src[i] !in ",}] \t\r\n") i++
        require(i > start) { "Unexpected character at line $line" }
        return src.substring(start, i)
    }
}

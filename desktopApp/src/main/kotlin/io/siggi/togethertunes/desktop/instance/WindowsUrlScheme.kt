package io.siggi.togethertunes.desktop.instance

import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Registers the `togethertunes:` scheme on Windows (PLAN.md A11) for the current user, pointing at the installed app's
 * launcher: `HKCU\Software\Classes\togethertunes` with `URL Protocol` and `shell\open\command` = `"<exe>" "%1"`.
 *
 * The app does it itself at every start of an installed copy (the launcher sets `jpackage.app-path`) instead of the
 * MSI: jpackage's installer has no option for URL schemes, and a per-user key needs no administrator. It is rewritten at
 * each start, so a copy installed elsewhere (or moved) takes the scheme over. Imported as a `.reg` file through
 * `reg import`, so the quotes in the command never go through command-line quoting.
 */
object WindowsUrlScheme {
    /** The `.reg` file that registers [scheme] for the launcher at [exe]. */
    fun regFile(exe: String, scheme: String = io.siggi.togethertunes.shared.nav.APP_LINK_SCHEME): String {
        val key = "HKEY_CURRENT_USER\\Software\\Classes\\$scheme" // not-ui
        val name = io.siggi.togethertunes.shared.AppVersion.NAME
        return buildString {
            append("Windows Registry Editor Version 5.00\r\n\r\n") // not-ui
            append("[$key]\r\n")
            append("@=${quote("URL:$name")}\r\n") // not-ui
            append("\"URL Protocol\"=\"\"\r\n") // not-ui
            append("\r\n[$key\\DefaultIcon]\r\n") // not-ui
            append("@=${quote("\"$exe\",0")}\r\n")
            append("\r\n[$key\\shell\\open\\command]\r\n") // not-ui
            append("@=${quote("\"$exe\" \"%1\"")}\r\n")
        }
    }

    /** A `.reg` string value: backslashes and quotes escaped. */
    internal fun quote(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /**
     * On Windows, in an installed copy (`jpackage.app-path` set): writes the registration in the background. Failures
     * are only logged; links then just don't open the app.
     */
    fun registerIfInstalled() {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return // not-ui
        val exe = System.getProperty("jpackage.app-path")?.takeIf { it.isNotEmpty() } ?: return // not-ui
        val thread = Thread({
            try {
                val file = File.createTempFile("togethertunes-scheme", ".reg") // not-ui
                try {
                    // .reg files are UTF-16 LE with a byte order mark (paths may have any characters).
                    file.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + regFile(exe).toByteArray(StandardCharsets.UTF_16LE))
                    val process = ProcessBuilder("reg", "import", file.absolutePath) // not-ui
                        .redirectErrorStream(true)
                        .start()
                    val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
                    if (process.waitFor() != 0) System.err.println("URL scheme: reg import failed: ${output.trim()}") // not-ui
                } finally {
                    file.delete()
                }
            } catch (e: Exception) {
                System.err.println("URL scheme: ${e.message}") // not-ui
            }
        }, "url-scheme") // not-ui
        thread.isDaemon = true
        thread.start()
    }
}

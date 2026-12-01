package io.siggi.togethertunes.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.ptr.IntByReference
import java.util.concurrent.TimeUnit

/**
 * The OS asks for reduced motion (PLAN.md A9 "Accessibility"), read when the window comes to the front, so a change in
 * the system settings applies without a restart:
 *
 * - Windows: Settings > Accessibility > Visual effects > Animation effects off (`SPI_GETCLIENTAREAANIMATION`).
 * - Linux: GNOME's `org.gnome.desktop.interface enable-animations` false (also set by its Reduce Animation switch).
 * - macOS (only for development; the Mac app is SwiftUI): Reduce Motion in the accessibility settings.
 *
 * Anything that can't be read counts as "no".
 */
object ReducedMotion {
    fun read(): Boolean = try {
        val os = System.getProperty("os.name").orEmpty().lowercase() // not-ui
        when {
            os.startsWith("windows") -> windows()
            os.contains("mac") -> command("defaults", "read", "com.apple.universalaccess", "reduceMotion") == "1"
            else -> command("gsettings", "get", "org.gnome.desktop.interface", "enable-animations") == "false"
        }
    } catch (e: Exception) {
        false
    } catch (e: LinkageError) {
        false
    }

    private interface User32 : Library {
        fun SystemParametersInfoW(action: Int, param: Int, value: IntByReference, winIni: Int): Boolean
    }

    private const val SPI_GETCLIENTAREAANIMATION = 0x1042

    private fun windows(): Boolean {
        val user32 = Native.load("user32", User32::class.java) // not-ui
        val on = IntByReference(1)
        return user32.SystemParametersInfoW(SPI_GETCLIENTAREAANIMATION, 0, on, 0) && on.value == 0
    }

    /** The command's output, trimmed; null when it fails or takes over a second. */
    private fun command(vararg args: String): String? {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        if (!p.waitFor(1, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return null
        }
        val out = p.inputStream.bufferedReader().readText().trim()
        return if (p.exitValue() == 0) out else null
    }
}

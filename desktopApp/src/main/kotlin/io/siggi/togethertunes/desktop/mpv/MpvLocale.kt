package io.siggi.togethertunes.desktop.mpv

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer

/**
 * libmpv needs the C library's numeric locale to be `C`: `mpv_create` returns NULL ("Non-C locale detected") otherwise,
 * because mpv parses and prints numbers with the C library. The JVM calls `setlocale(LC_ALL, "")` at startup, so under a
 * desktop locale like `en_US.UTF-8` or `de_DE.UTF-8` (most Linux desktops) no player would start. [ensureCNumeric] sets
 * `LC_NUMERIC` back to `C` before every `mpv_create` (in [Mpv] and the self-test).
 *
 * Nothing else in the app depends on the C library's numeric locale: Java formats and parses numbers itself (with
 * `Locale`), SQLite's number conversion is locale-independent, and the other native code (JNA, dbus-java's pure-Java
 * transport, Skia) doesn't format numbers through the C library. The other categories (`LC_CTYPE` for UTF-8 file names,
 * `LC_MESSAGES`, …) stay as they are.
 *
 * Windows is left out: mpv there doesn't check the locale, and each C runtime has its own.
 */
object MpvLocale {
    @Suppress("FunctionName", "ktlint:standard:function-naming")
    private interface CLib : Library {
        /** Returns a pointer to a static string owned by libc (not to be freed), or null. */
        fun setlocale(category: Int, locale: String?): Pointer?
    }

    /** `LC_NUMERIC` on this platform, or null where the locale isn't touched. */
    internal val lcNumeric: Int? = when {
        Platform.isWindows() -> null
        Platform.isLinux() -> 1 // glibc and musl
        Platform.isMac() || Platform.isFreeBSD() || Platform.isOpenBSD() || Platform.isNetBSD() -> 4
        else -> null
    }

    private val libc: CLib? by lazy {
        if (lcNumeric == null) {
            null
        } else {
            runCatching { Native.load(Platform.C_LIBRARY_NAME, CLib::class.java) }.getOrNull()
        }
    }

    /** The current `LC_NUMERIC`, or null where it isn't known (Windows, no libc). */
    fun numeric(): String? {
        val cat = lcNumeric ?: return null
        return synchronized(this) { libc?.setlocale(cat, null)?.getString(0) }
    }

    /**
     * Sets `LC_NUMERIC` to `C` if it isn't (process-wide; `setlocale` isn't thread-safe, so the app's own calls are
     * serialised here). Returns the locale it was before when it changed it, else null.
     */
    fun ensureCNumeric(): String? {
        val cat = lcNumeric ?: return null
        val c = libc ?: return null
        return synchronized(this) {
            val before = c.setlocale(cat, null)?.getString(0)
            if (before == null || before == "C") return@synchronized null
            c.setlocale(cat, "C")
            System.err.println("libmpv: LC_NUMERIC was $before, set to C") // not-ui (log)
            before
        }
    }

    /** Sets `LC_NUMERIC` to [locale] (tests); returns whether the C library accepted it. */
    internal fun setNumeric(locale: String): Boolean {
        val cat = lcNumeric ?: return false
        val c = libc ?: return false
        return synchronized(this) { c.setlocale(cat, locale) != null }
    }

    /** `mpv_create` with the numeric locale it needs; null when mpv refuses (the reason includes the locale). */
    internal fun create(lib: LibMpv): Pointer? {
        ensureCNumeric()
        return lib.mpv_create()
    }

    /** Why `mpv_create` returned NULL, for the error message. */
    internal fun createFailedMessage(): String {
        val n = numeric()
        return if (n != null && n != "C") "mpv_create failed (LC_NUMERIC is $n)" else "mpv_create failed" // not-ui
    }
}

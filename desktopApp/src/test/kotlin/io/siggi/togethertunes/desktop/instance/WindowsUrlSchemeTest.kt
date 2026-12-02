package io.siggi.togethertunes.desktop.instance

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowsUrlSchemeTest {
    @Test
    fun theRegFileRegistersTheSchemeForTheLauncher() {
        val exe = "C:\\Users\\Siggi\\AppData\\Local\\TogetherTunes\\TogetherTunes.exe"
        val reg = WindowsUrlScheme.regFile(exe)
        val expected = listOf(
            "Windows Registry Editor Version 5.00",
            "",
            "[HKEY_CURRENT_USER\\Software\\Classes\\togethertunes]",
            "@=\"URL:TogetherTunes\"",
            "\"URL Protocol\"=\"\"",
            "",
            "[HKEY_CURRENT_USER\\Software\\Classes\\togethertunes\\DefaultIcon]",
            "@=\"\\\"C:\\\\Users\\\\Siggi\\\\AppData\\\\Local\\\\TogetherTunes\\\\TogetherTunes.exe\\\",0\"",
            "",
            "[HKEY_CURRENT_USER\\Software\\Classes\\togethertunes\\shell\\open\\command]",
            "@=\"\\\"C:\\\\Users\\\\Siggi\\\\AppData\\\\Local\\\\TogetherTunes\\\\TogetherTunes.exe\\\" \\\"%1\\\"\"",
            "",
        ).joinToString("\r\n")
        assertEquals(expected, reg)
    }

    @Test
    fun quotesAndBackslashesAreEscaped() {
        assertEquals("\"a\\\\b \\\"c\\\"\"", WindowsUrlScheme.quote("a\\b \"c\""))
        assertTrue(WindowsUrlScheme.regFile("C:\\Program Files\\Tünes\\T.exe").contains("Program Files\\\\Tünes"))
    }
}

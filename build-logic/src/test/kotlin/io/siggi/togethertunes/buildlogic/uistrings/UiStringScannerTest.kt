package io.siggi.togethertunes.buildlogic.uistrings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UiStringScannerTest {
    private val composeFile = "ui-compose/src/commonMain/kotlin/io/siggi/togethertunes/ui/Search.kt"

    private fun names(path: String, content: String) = UiStringScanner.scan(path, content).map { it.name to it.line }

    @Test
    fun plantedNameInComposeCodeIsFound() {
        val src = """
            package x

            @Composable
            fun SearchButton() {
                Button(onClick = {}) { Text("Search YouTube") }
            }
        """.trimIndent()
        val findings = UiStringScanner.scan(composeFile, src)
        assertEquals(1, findings.size)
        assertEquals("YouTube", findings[0].name)
        assertEquals(5, findings[0].line)
        assertTrue(findings[0].toString().startsWith("$composeFile:5: \"YouTube\""))
    }

    @Test
    fun matchingIgnoresCase() {
        assertEquals(listOf("YouTube" to 1, "Spotify" to 1, "TIDAL" to 1), names(composeFile, """val a = "youtube SPOTIFY Tidal""""))
    }

    @Test
    fun everyListedServiceIsCaught() {
        for (name in listOf("YouTube", "Spotify", "TIDAL", "VRChat", "VRCDN", "Euro Truck Simulator 2", "American Truck Simulator", "ETS2", "ATS")) {
            assertTrue(names(composeFile, "val a = \"Works with $name\"").isNotEmpty(), name)
        }
    }

    @Test
    fun shortNamesMatchOnlyWholeWords() {
        assertEquals(emptyList<Pair<String, Int>>(), names(composeFile, """val a = "stats, formats, cats and bets2""""))
        assertEquals(listOf("ATS" to 1), names(composeFile, """val a = "ATS mode""""))
        assertEquals(listOf("YouTube" to 1), names(composeFile, """val a = "openYoutubeLink""""))
    }

    @Test
    fun commentsAreNotScanned() {
        val src = """
            // Search YouTube for the song.
            /* Spotify links /* nested TIDAL */ still a comment */
            /** KDoc: VRChat */
            val label = "Search online"
        """.trimIndent()
        assertEquals(emptyList<Pair<String, Int>>(), names(composeFile, src))
    }

    @Test
    fun notUiCommentExemptsItsLine() {
        val src = """
            val route = "/api/imports/youtube" // not-ui
            val label = "YouTube"
            val other = "youtube" // not-ui: request path
        """.trimIndent()
        assertEquals(listOf("YouTube" to 2), names(composeFile, src))
    }

    @Test
    fun templatesAreCodeNotText() {
        val src = """
            val a = "${'$'}{item.youtubeUrl} and ${'$'}youtubeId"
            val b = "Open on YouTube ${'$'}{x}"
            val c = "${'$'}{if (on) "Spotify" else "none"}"
        """.trimIndent()
        assertEquals(listOf("YouTube" to 2, "Spotify" to 3), names(composeFile, src))
    }

    @Test
    fun rawAndEscapedStringsAndCharLiterals() {
        val src = "val q = '\"'\n" +
            "val r = \"\"\"\n  first line\n  Listen on Deezer\n\"\"\"\n" +
            "val s = \"say \\\"TIDAL\\\"\"\n" +
            "val t = \"line\\nSpotify\"\n"
        assertEquals(listOf("Deezer" to 2, "TIDAL" to 6, "Spotify" to 7), names(composeFile, src))
    }

    @Test
    fun swiftLiteralsInterpolationAndRawStrings() {
        val path = "apple/TogetherTunes/Views/SearchView.swift"
        val src = """
            Text("Search Spotify")
            Text("\(item.youtubeUrl)")
            Text(#"Raw "TIDAL" text"#)
            let x = ""${'"'}
              On YouTube
              ""${'"'}
            let route = "/api/imports/youtube" // not-ui
        """.trimIndent()
        assertEquals(listOf("Spotify" to 1, "TIDAL" to 3, "YouTube" to 4), names(path, src))
    }

    @Test
    fun androidStringResources() {
        val path = "androidApp/src/main/res/values/strings.xml"
        val src = """
            <resources>
                <!-- YouTube is never named -->
                <string name="youtube_hint">A link to a song or video.</string>
                <string name="search">Search on Spotify</string>
                <string-array name="sources">
                    <item>From a link</item>
                    <item>TIDAL</item>
                </string-array>
                <plurals name="songs"><item quantity="one">%d song on SoundCloud</item></plurals>
            </resources>
        """.trimIndent()
        assertEquals(listOf("Spotify" to 4, "TIDAL" to 7, "SoundCloud" to 9), names(path, src))
    }

    @Test
    fun composeStringResources() {
        val path = "ui-compose/src/commonMain/composeResources/values-de/strings.xml"
        val src = "<resources>\n<string name=\"a\">Auf YouTube suchen</string>\n</resources>"
        assertEquals(listOf("YouTube" to 2), names(path, src))
    }

    @Test
    fun xcstringsValuesAndSourceKeys() {
        val path = "apple/TogetherTunes/Localizable.xcstrings"
        val src = """
            {
              "sourceLanguage" : "en",
              "strings" : {
                "Search YouTube" : {},
                "youtube_hint" : {
                  "comment" : "YouTube is not shown",
                  "localizations" : {
                    "en" : { "stringUnit" : { "state" : "translated", "value" : "A link to a song or video." } }
                  }
                },
                "Songs" : {
                  "localizations" : {
                    "de" : { "variations" : { "plural" : {
                      "one" : { "stringUnit" : { "state" : "translated", "value" : "%lld Lied" } },
                      "other" : { "stringUnit" : { "state" : "translated", "value" : "%lld Lieder auf Spotify" } }
                    } } }
                  }
                }
              },
              "version" : "1.0"
            }
        """.trimIndent()
        assertEquals(listOf("YouTube" to 4, "Spotify" to 15), names(path, src))
    }

    @Test
    fun appleStringsFilesIncludingUtf16() {
        val path = "apple/TogetherTunes/de.lproj/Localizable.strings"
        val src = "/* Spotify in a comment */\n\"search\" = \"Auf TIDAL suchen\";\n"
        assertEquals(listOf("TIDAL" to 2), names(path, src))
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + src.toByteArray(Charsets.UTF_16LE)
        assertEquals(listOf("TIDAL"), UiStringScanner.scan(path, utf16).map { it.name })
    }

    @Test
    fun whatIsScanned() {
        val k = UiStringScanner.Kind.KOTLIN
        assertEquals(k, UiStringScanner.classify("ui-compose/src/commonMain/kotlin/a/B.kt"))
        assertEquals(k, UiStringScanner.classify("androidApp/src/main/kotlin/a/MainActivity.kt"))
        assertEquals(k, UiStringScanner.classify("desktopApp/src/main/kotlin/a/Main.kt"))
        assertEquals(k, UiStringScanner.classify("shared/src/commonMain/kotlin/io/siggi/togethertunes/viewmodel/SearchState.kt"))
        assertEquals(k, UiStringScanner.classify("shared/src/commonMain/kotlin/io/siggi/togethertunes/library/LibraryViewModel.kt"))
        assertEquals(UiStringScanner.Kind.SWIFT, UiStringScanner.classify("apple/TogetherTunes/App.swift"))
        // Not UI: shared's API models and network code, tests, build output, other folders, non-values XML.
        assertNull(UiStringScanner.classify("shared/src/commonMain/kotlin/io/siggi/togethertunes/api/Imports.kt"))
        assertNull(UiStringScanner.classify("ui-compose/src/commonTest/kotlin/a/BTest.kt"))
        assertNull(UiStringScanner.classify("androidApp/src/androidTest/kotlin/a/UiTest.kt"))
        assertNull(UiStringScanner.classify("apple/TogetherTunesTests/SomeTests.swift"))
        assertNull(UiStringScanner.classify("ui-compose/build/generated/a/B.kt"))
        assertNull(UiStringScanner.classify("build-logic/src/main/kotlin/a/B.kt"))
        assertNull(UiStringScanner.classify("tools/x/Y.kt"))
        assertNull(UiStringScanner.classify("androidApp/src/main/AndroidManifest.xml"))
        assertNull(UiStringScanner.classify("androidApp/src/main/res/layout/main.xml"))
        assertNull(UiStringScanner.classify("ui-compose/build.gradle.kts"))
        assertEquals(emptyList<Finding>(), UiStringScanner.scan("shared/src/commonMain/kotlin/a/api/Imports.kt", "val p = \"/api/imports/youtube\""))
    }

    @Test
    fun discordIsAServiceName() {
        assertEquals(listOf("Discord" to 1), names(composeFile, """val a = "Share on Discord""""))
    }

    @Test
    fun uiAllowExemptsDiscordOnlyOnItsLineAndOnlyInTheFeaturesFiles() {
        val src = """
            const val SETTING = "Show what's playing on Discord" // ui-allow: Discord
            const val OTHER = "Discord friends"
            const val SPOTIFY = "Spotify" // ui-allow: Spotify
            const val BOTH = "Discord and YouTube" // ui-allow: Discord
        """.trimIndent()
        val feature = "shared/src/commonMain/kotlin/io/siggi/togethertunes/shared/viewmodel/DiscordStatusLabels.kt"
        assertEquals(listOf("Discord" to 2, "Spotify" to 3, "YouTube" to 4), names(feature, src))
        // Elsewhere the marker doesn't count.
        assertEquals(listOf("Discord" to 1, "Discord" to 2, "Spotify" to 3, "YouTube" to 4, "Discord" to 4), names(composeFile, src))
    }

    @Test
    fun uiAllowInSwiftFeatureFiles() {
        val src = "let title = \"Show what's playing on Discord?\" // ui-allow: Discord"
        assertEquals(emptyList<Pair<String, Int>>(), names("apple/Mac/DiscordStatusPrompt.swift", src))
        assertEquals(listOf("Discord" to 1), names("apple/Mac/SettingsView.swift", src))
    }
}

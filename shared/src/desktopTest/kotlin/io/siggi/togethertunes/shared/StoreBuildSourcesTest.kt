package io.siggi.togethertunes.shared

import io.siggi.togethertunes.shared.webtraces.WEB_TRACES_DIR
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The two copies of src/linkFeatures/ (PLAN.md A12, "Store builds with no trace of the link features"): the store
 * build's (src/linkFeatures/store/) declares the neutral names common code calls, the same as the full one, and
 * nothing of the link features; the models whose JSON has the link features' fields differ only in those fields.
 * tools/store-scan.py checks the built apps themselves.
 */
class StoreBuildSourcesTest {
    private val src: File = File(WEB_TRACES_DIR).parentFile.parentFile.parentFile
    private val full = File(src, "linkFeatures/full/kotlin")
    private val store = File(src, "linkFeatures/store/kotlin")

    /** The code of [f] without its comments. */
    private fun code(f: File): String = f.readText()
        .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString("\n") { it.substringBefore("//") }

    private fun files(dir: File): List<File> = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()

    /** The names declared at the top level of [dir]'s files (classes, objects, interfaces, functions, properties). */
    private fun topLevel(dir: File): Set<String> = files(dir).flatMap { f ->
        Regex("""(?m)^(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:internal|private|public|data|sealed|enum|abstract|open|const|inline|fun)\s+)*(?:class|object|interface|fun|val|var)\s+(?:<[^>]+>\s*)?(?:[\w.]+\.)?(\w+)""")
            .findAll(code(f)).filterNot { it.value.startsWith("private") }.map { it.groupValues[1] }.toList()
    }.toSet()

    @Test
    fun theStoreCopyDeclaresOnlyNamesTheFullOneHasToo() {
        assertTrue(File(src, "commonMain").isDirectory, "found shared/src at $src")
        val missing = topLevel(store) - topLevel(full)
        assertTrue(missing.isEmpty(), "declared only in the store copy: $missing")
    }

    @Test
    fun theStoreCopyNamesNoLinkFeature() {
        val words = listOf(
            "youtu", "ytsucks", "yt-", "/api/imports", "/api/youtube", "addfromlink", "add from link", "requestlink", "request link",
            "linkimport", "link import", "from a link", "add links", "online", "refetch", "fetch", "service",
            "video search", "videosearch", "find video", "findvideo", "source",
        )
        for (f in files(store)) {
            val text = code(f).lines().filterNot { it.startsWith("import ") || it.startsWith("package ") }.joinToString("\n").lowercase()
            for (w in words) assertTrue(w !in text, "${f.name} names \"$w\"")
        }
    }

    /** The properties of `data class [name](…)` in [text]. */
    private fun properties(text: String, name: String): List<String> {
        val m = Regex("""data class $name\((.*?)\n\)""", RegexOption.DOT_MATCHES_ALL).find(text) ?: error("no $name")
        return Regex("""(?m)^\s+val (\w+)""").findAll(m.groupValues[1]).map { it.groupValues[1] }.toList()
    }

    @Test
    fun theStoreModelsDifferOnlyInTheLinkFeaturesFields() {
        val linkFields = mapOf(
            "ItemSummary" to listOf("source", "youtubeId"),
            "ItemDetails" to listOf("source", "youtubeId"),
            "RoomStateYou" to listOf("canYoutube"),
            "RoomItem" to listOf("source"),
            "GuestSettings" to listOf("canYoutube"),
            "GuestSwitches" to listOf("canYoutube"),
            "JobItem" to listOf("source"),
        )
        val fullText = files(full).filter { it.name == "SharedModels.kt" }.joinToString("\n") { code(it) }
        val storeText = files(store).filter { it.name == "SharedModels.kt" }.joinToString("\n") { code(it) }
        for ((name, fields) in linkFields) {
            assertEquals(properties(fullText, name) - fields.toSet(), properties(storeText, name), name)
            assertTrue(fields.all { it in properties(fullText, name) }, "$name: the full copy has $fields")
        }
    }
}

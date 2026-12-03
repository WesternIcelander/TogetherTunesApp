package io.siggi.togethertunes.shared

import io.siggi.togethertunes.shared.webtraces.WEB_TRACES_DIR
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The two copies of src/linkTexts/ (PLAN.md A12, "Store builds without fetching from links"): the store builds'
 * (compiled only into the Apple apps' AppStore configuration) declares the same names as the full one, and none of
 * its texts, so a store build compiles and names no link feature.
 */
class StoreBuildSourcesTest {
    private val src: File = File(WEB_TRACES_DIR).parentFile.parentFile.parentFile
    private val dir = "kotlin/io/siggi/togethertunes/shared/viewmodel"

    private fun file(copy: String, name: String): String = File(src, "linkTexts/$copy/$dir/$name").readText()

    /** The names of [kind] declared at the top or in the object in [text], not counting private ones. */
    private fun names(text: String, kind: String): List<String> =
        Regex("""(?m)^ {0,4}(?:internal )?$kind (\w+)""").findAll(text).map { it.groupValues[1] }.toList()

    @Test
    fun bothCopiesDeclareTheSameNames() {
        assertTrue(File(src, "commonMain").isDirectory, "found shared/src at $src")
        for (name in listOf("LinkTexts.kt", "ServiceBoxTexts.kt")) {
            val full = file("full", name)
            val store = file("store", name)
            for (kind in listOf("const val", "fun", "object")) {
                assertEquals(names(full, kind).sorted(), names(store, kind).sorted(), "$name: the ${kind}s")
            }
        }
    }

    @Test
    fun theStoreCopyHasNoTexts() {
        val store = file("store", "LinkTexts.kt")
        val literals = Regex(""""([^"]*)"""").findAll(store.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/**") }.joinToString("\n"))
            .map { it.groupValues[1] }.toList()
        assertTrue(literals.isNotEmpty() && literals.all { it.isEmpty() }, "every text of the store copy is empty: $literals")
        assertTrue("LINK_TEXTS_STORE_BUILD: Boolean = true" in store)
        assertTrue("LINK_TEXTS_STORE_BUILD: Boolean = false" in file("full", "LinkTexts.kt"))
        val boxes = file("store", "ServiceBoxTexts.kt")
        assertTrue(Regex(""""[^"\n]+"""").findAll(boxes).all { it.value == "\"UNUSED_PARAMETER\"" }, "the store's service box texts are empty")
    }
}

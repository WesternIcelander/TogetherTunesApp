package io.siggi.togethertunes.buildlogic.notices

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class NoticesRendererTest {
    private fun lib(group: String, artifact: String, vararg licenses: Pair<String?, String?>) =
        Library(group, artifact, "1.0", null, "https://example.org/$artifact", null, licenses.map { PomLicense(it.first, it.second) })

    @Test
    fun pomLicencesAreMappedToSpdxIds() {
        assertEquals("Apache-2.0", Licenses.spdx("The Apache Software License, Version 2.0", null))
        assertEquals("Apache-2.0", Licenses.spdx("Apache-2.0", null))
        assertEquals("Apache-2.0", Licenses.spdx("whatever", "https://www.apache.org/licenses/LICENSE-2.0.txt"))
        assertEquals("MIT", Licenses.spdx("MIT https://opensource.org/license/mit", null))
        assertEquals("MIT", Licenses.spdx("The MIT License", null))
        assertEquals("BSD-3-Clause", Licenses.spdx("New BSD License", null))
        assertEquals("BSD-2-Clause", Licenses.spdx("Simplified BSD", null))
        assertEquals("EPL-2.0", Licenses.spdx("Eclipse Public License v2.0", null))
        assertEquals("LGPL-2.1-or-later", Licenses.spdx("GNU Lesser General Public License, version 2.1", null))
        assertNull(Licenses.spdx("Some custom licence", "https://example.org/licence"))
        assertNull(Licenses.spdx(null, null))
        // "mit" inside another word isn't MIT.
        assertNull(Licenses.spdx("Permitted use licence", null))
    }

    @Test
    fun everyKnownLicenceHasItsText() {
        for (id in Licenses.KNOWN) assertTrue(Licenses.text(id).length > 300, id)
    }

    @Test
    fun aLibraryWithoutAKnownLicenceStopsTheBuild() {
        val e = assertThrows<NoticesRenderer.UnknownLicenseException> {
            NoticesRenderer.render("T", "H", emptyList(), emptyList(), listOf(lib("a", "b"), lib("c", "d", "Custom" to null)), emptyList(), emptyMap())
        }
        assertTrue(e.message!!.contains("a:b:1.0 (POM says: nothing)"), e.message)
        assertTrue(e.message!!.contains("c:d:1.0 (POM says: Custom <null>)"), e.message)
        // An override names it.
        val text = NoticesRenderer.render("T", "H", emptyList(), emptyList(), listOf(lib("a", "b")), emptyList(), mapOf("a:*" to "MIT"))
        assertTrue(text.contains("a (MIT)"), text)
        assertThrows<IllegalArgumentException> {
            NoticesRenderer.render("T", "H", emptyList(), emptyList(), listOf(lib("a", "b")), emptyList(), mapOf("a:b" to "WTFPL"))
        }
    }

    @Test
    fun theFileListsLibrariesByGroupWithEachLicenceTextOnce() {
        val text = NoticesRenderer.render(
            "TogetherTunes: third-party notices",
            "Header text.",
            listOf("Native section\n--------------\n\nlibmpv (GPL-3.0-or-later)."),
            listOf("GPL-3.0-or-later"),
            listOf(
                lib("io.ktor", "ktor-client-core", "Apache-2.0" to null),
                lib("io.ktor", "ktor-io", "The Apache License, Version 2.0" to null),
                lib("net.java.dev.jna", "jna", "LGPL-2.1-or-later" to null, "Apache-2.0" to null),
                lib("org.slf4j", "slf4j-api", "MIT" to null),
            ),
            listOf(
                EmbeddedNotice("org.slf4j:slf4j-api", "META-INF/LICENSE.txt", "Copyright (c) 2004-2023 QOS.ch\n\nPermission is hereby granted"),
                EmbeddedNotice("x:y", "META-INF/LICENSE", "Copyright (c) 2004-2023 QOS.ch\nPermission is hereby granted"),
            ),
            emptyMap(),
        )
        assertTrue(text.startsWith("TogetherTunes: third-party notices\n==================================\n\nHeader text.\n\nNative section"), text)
        assertTrue(text.contains("io.ktor (Apache-2.0)\n  https://example.org/ktor-client-core, https://example.org/ktor-io\n  ktor-client-core 1.0, ktor-io 1.0\n"), text)
        assertTrue(text.contains("net.java.dev.jna (LGPL-2.1-or-later / Apache-2.0)"), text)
        // The same notice from two libraries appears once, naming both.
        assertTrue(text.contains("--- org.slf4j:slf4j-api, x:y (META-INF/LICENSE.txt) ---"), text)
        for (id in listOf("Apache-2.0", "MIT", "LGPL-2.1-or-later", "GPL-3.0-or-later")) {
            assertEquals(1, Regex("^--- ${Regex.escape(id)} ---$", RegexOption.MULTILINE).findAll(text).count(), id)
        }
        assertFalse(text.contains("--- BSD-3-Clause ---"))
        // Licences in the order of Licenses.KNOWN.
        assertTrue(text.indexOf("--- Apache-2.0 ---") < text.indexOf("--- MIT ---"))
        assertTrue(text.indexOf("--- LGPL-2.1-or-later ---") < text.indexOf("--- GPL-3.0-or-later ---"))
    }

    @Test
    fun noticeFilesAreKeptAndPlainLicenceCopiesLeftOut() {
        assertTrue(NoticesRenderer.isNoticePath("META-INF/NOTICE"))
        assertTrue(NoticesRenderer.isNoticePath("META-INF/LICENSE.txt"))
        assertTrue(NoticesRenderer.isNoticePath("META-INF/maven/org.xerial/sqlite-jdbc/LICENSE.zentus"))
        assertTrue(NoticesRenderer.isNoticePath("LICENSE"))
        assertFalse(NoticesRenderer.isNoticePath("META-INF/LICENSE/"))
        assertFalse(NoticesRenderer.isNoticePath("io/x/License.class"))
        assertFalse(NoticesRenderer.isNoticePath("docs/notice.txt"))
        assertTrue(NoticesRenderer.isWorthIncluding("META-INF/NOTICE", "Apache License Version 2.0 TERMS AND CONDITIONS ..."))
        assertFalse(NoticesRenderer.isWorthIncluding("META-INF/LICENSE", Licenses.text("Apache-2.0")))
        assertTrue(NoticesRenderer.isWorthIncluding("META-INF/LICENSE", "Copyright (c) 2006 Someone\nPermission is hereby granted"))
        assertFalse(NoticesRenderer.isWorthIncluding("META-INF/NOTICE", "  \n"))
    }

    @Test
    fun aPomIsReadAndLicencesAreInheritedFromItsParent() {
        val child = Pom.parse(
            """
            <?xml version="1.0"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <parent><groupId>com.example</groupId><artifactId>parent</artifactId><version>7</version></parent>
              <artifactId>child</artifactId>
              <name>Child
                library</name>
              <url>https://example.com/child</url>
            </project>
            """.trimIndent(),
        )
        assertEquals("com.example", child.group)
        assertEquals("7", child.version)
        assertEquals("Child library", child.name)
        assertEquals("com.example:parent:7", child.parent)
        val parent = Pom.parse(
            """<project><groupId>com.example</groupId><artifactId>parent</artifactId><version>7</version>
              <organization><name>Example Inc.</name></organization>
              <licenses><license><name>MIT</name><url>https://opensource.org/licenses/MIT</url></license></licenses></project>""",
        )
        val library = Library.of(child) { if (it == "com.example:parent:7") parent else null }
        assertEquals(listOf(PomLicense("MIT", "https://opensource.org/licenses/MIT")), library.licenses)
        assertEquals(library, Library.decode(library.encode()))
        assertThrows<Exception> { Pom.parse("""<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><project>&e;</project>""") }
    }
}

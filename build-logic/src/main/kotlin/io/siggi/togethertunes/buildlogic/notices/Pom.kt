package io.siggi.togethertunes.buildlogic.notices

import org.w3c.dom.Element
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** One `<license>` of a POM. */
data class PomLicense(val name: String?, val url: String?)

/** What the notices need from a Maven POM. */
data class Pom(
    val group: String,
    val artifact: String,
    val version: String,
    val name: String?,
    val url: String?,
    val organization: String?,
    val licenses: List<PomLicense>,
    /** `group:artifact:version` of the parent POM, if any (licences are inherited from it). */
    val parent: String?,
) {
    companion object {
        /** Reads a POM (no external entities, no namespaces needed). */
        fun parse(xml: String): Pom {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val root = factory.newDocumentBuilder().parse(xml.byteInputStream()).documentElement
            fun Element.child(name: String): Element? {
                val nodes = childNodes
                for (i in 0 until nodes.length) {
                    val n = nodes.item(i)
                    if (n is Element && n.tagName == name) return n
                }
                return null
            }
            fun Element.text(name: String): String? = child(name)?.textContent?.trim()?.replace(Regex("\\s+"), " ")?.ifEmpty { null }
            val parent = root.child("parent")
            val parentGav = parent?.let { p ->
                val g = p.text("groupId"); val a = p.text("artifactId"); val v = p.text("version")
                if (g != null && a != null && v != null) "$g:$a:$v" else null
            }
            val licenses = root.child("licenses")?.let { ls ->
                val out = mutableListOf<PomLicense>()
                val nodes = ls.childNodes
                for (i in 0 until nodes.length) {
                    val l = nodes.item(i) as? Element ?: continue
                    if (l.tagName == "license") out += PomLicense(l.text("name"), l.text("url"))
                }
                out
            }.orEmpty()
            return Pom(
                group = root.text("groupId") ?: parent?.text("groupId").orEmpty(),
                artifact = root.text("artifactId").orEmpty(),
                version = root.text("version") ?: parent?.text("version").orEmpty(),
                name = root.text("name"),
                url = root.text("url"),
                organization = root.child("organization")?.text("name"),
                licenses = licenses,
                parent = parentGav,
            )
        }
    }
}

/**
 * A library as the notices list it: its coordinates, name and project page from its POM and the licences, inherited
 * from the parent POMs when its own lists none. Encoded as one line for the task's inputs.
 */
data class Library(
    val group: String,
    val artifact: String,
    val version: String,
    val name: String?,
    val url: String?,
    val organization: String?,
    val licenses: List<PomLicense>,
) {
    val id: String get() = "$group:$artifact"

    fun encode(): String {
        fun clean(s: String?) = s.orEmpty().replace(Regex("[\\u0000-\\u001f]"), " ")
        return listOf(
            clean(group), clean(artifact), clean(version), clean(name), clean(url), clean(organization),
            licenses.joinToString(LIST) { clean(it.name) + PAIR + clean(it.url) },
        ).joinToString(FIELD)
    }

    companion object {
        private const val FIELD = "\u001f"
        private const val LIST = "\u001e"
        private const val PAIR = "\u001d"

        fun decode(line: String): Library {
            val f = line.split(FIELD)
            require(f.size == 7) { "Bad library line: $line" }
            return Library(
                f[0], f[1], f[2], f[3].ifEmpty { null }, f[4].ifEmpty { null }, f[5].ifEmpty { null },
                if (f[6].isEmpty()) emptyList() else f[6].split(LIST).map {
                    val (n, u) = it.split(PAIR, limit = 2) + listOf("")
                    PomLicense(n.ifEmpty { null }, u.ifEmpty { null })
                },
            )
        }

        /** The library [pom] describes, with the licences of the first parent in [parents] that has some. */
        fun of(pom: Pom, parents: (String) -> Pom?): Library {
            var licenses = pom.licenses
            var next = pom.parent
            var depth = 0
            while (licenses.isEmpty() && next != null && depth++ < 10) {
                val p = parents(next) ?: break
                licenses = p.licenses
                next = p.parent
            }
            return Library(pom.group, pom.artifact, pom.version, pom.name, pom.url, pom.organization, licenses)
        }
    }
}

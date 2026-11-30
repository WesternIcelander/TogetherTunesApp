package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.LinkedItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The linked media editor (the web's `links.ts`; library-and-ingest.md#linked-media): the list operations and
// checks (the same rules the server enforces on `PUT /api/items/{id}/links`), the save body and the refusal texts.
// The labels and the song menu's entries are in SongRules (`linkTypeLabel`, `linkNames`, `externalText`).

/** The link types, in the editor's order. */
val LINK_TYPES: List<String> = listOf(LinkType.MUSIC_VIDEO, LinkType.LYRIC_VIDEO, LinkType.EXTERNAL)

/** Most links one item may have. */
const val MAX_LINKS = 20

/** Longest external URL. */
const val MAX_LINK_URL = 2000

/** Longest label (characters). */
const val MAX_LINK_LABEL = 100

/** One link of the editor's list: a video type with [item], or `external` with [url] and [label]. */
data class EditLink(
    val type: String,
    val item: LinkedItem? = null,
    val url: String? = null,
    val label: String? = null,
) {
    companion object {
        fun of(l: ItemLink): EditLink = EditLink(l.type, l.item, l.url, l.label)
    }
}

/** The names of the editor's links ("Music Video", "Music Video 2", …). */
fun editLinkNames(links: List<EditLink>): List<String> = linkNames(links.map { ItemLink("", it.type, it.item, it.url, it.label) })

private val CONTROL_OR_SPACE = Regex("[\\u0000-\\u001f\\u007f\\s]+")

/** The cleaned label: control characters and runs of whitespace become one space, trimmed. */
fun cleanLabel(label: String): String = label.replace(CONTROL_OR_SPACE, " ").trim()

private val CONTROL_OR_SPACE_CHAR = Regex("[\\u0000- \\u007f]")
private val HTTP_URL = Regex("^(https?)://([^/?#]*)", RegexOption.IGNORE_CASE)
private val PORT = Regex(":\\d*$")

/** [text] as an external link's URL (trimmed), or null if it isn't an http(s) URL with a host. */
fun externalUrl(text: String): String? {
    val s = text.trim()
    if (s.isEmpty() || s.length > MAX_LINK_URL) return null
    if (CONTROL_OR_SPACE_CHAR.containsMatchIn(s)) return null
    val m = HTTP_URL.find(s) ?: return null
    val authority = m.groupValues[2]
    if (authority.contains('@')) return null
    val host = authority.replace(PORT, "")
    if (host.isEmpty() || host == "[]") return null
    return s
}

/** The list with entry [i] moved by [delta] (unchanged when it can't move). */
fun <T> moveLink(list: List<T>, i: Int, delta: Int): List<T> {
    val j = i + delta
    if (i !in list.indices || j !in list.indices) return list.toList()
    val out = list.toMutableList()
    val moved = out[i]
    out[i] = out[j]
    out[j] = moved
    return out
}

/** The list without entry [i]. */
fun <T> removeLink(list: List<T>, i: Int): List<T> = list.filterIndexed { k, _ -> k != i }

/** The number of characters (code points) of [s], as the server counts them. */
private fun chars(s: String): Int = codePoints(s)

/**
 * Why [add] can't join [list] on item [itemId], or null when it can: the count, a link to the item itself, the same
 * item or URL twice, a bad URL or label.
 */
fun addLinkProblem(itemId: String, list: List<EditLink>, add: EditLink): String? {
    if (list.size >= MAX_LINKS) return "An item can have at most $MAX_LINKS linked media."
    if (add.type == LinkType.EXTERNAL) {
        val url = externalUrl(add.url.orEmpty()) ?: return "Enter a link starting with http:// or https://."
        if (chars(cleanLabel(add.label.orEmpty())) > MAX_LINK_LABEL) return "The label can be at most $MAX_LINK_LABEL characters."
        if (list.any { it.type == LinkType.EXTERNAL && it.url == url }) return "This link is already in the list."
        return null
    }
    val item = add.item ?: return "Choose an item."
    if (item.id == itemId) return "A song can't link to itself."
    if (list.any { it.item != null && it.item.id == item.id }) return "This item is already linked."
    return null
}

/** `PUT /api/items/{id}/links`'s body for the list. */
fun linksBody(list: List<EditLink>): JsonObject = JsonObject(
    mapOf(
        "links" to JsonArray(
            list.map { l ->
                JsonObject(
                    buildMap {
                        put("type", JsonPrimitive(l.type))
                        if (l.type == LinkType.EXTERNAL) {
                            put("url", JsonPrimitive(l.url.orEmpty().trim()))
                            val label = cleanLabel(l.label.orEmpty())
                            if (label.isNotEmpty()) put("label", JsonPrimitive(label))
                        } else {
                            put("itemId", JsonPrimitive(l.item?.id.orEmpty()))
                        }
                    },
                )
            },
        ),
    ),
)

/** Whether two lists save the same (type, target or URL, label, order). */
fun sameLinks(a: List<EditLink>, b: List<EditLink>): Boolean = linksBody(a) == linksBody(b)

/** What a `400 invalid_link` reason means, for the editor. */
fun invalidLinkText(reason: String?): String = when (reason) {
    "bad_type" -> "That isn't a type of linked media."
    "self_link" -> "A song can't link to itself."
    "duplicate" -> "The same item or link is in the list twice."
    "bad_url" -> "An external link needs a link starting with http:// or https://."
    "bad_label" -> "The label can be at most $MAX_LINK_LABEL characters."
    "not_an_item" -> "A video link needs an item from the library."
    "too_many" -> "An item can have at most $MAX_LINKS linked media."
    else -> "These linked media can't be saved."
}

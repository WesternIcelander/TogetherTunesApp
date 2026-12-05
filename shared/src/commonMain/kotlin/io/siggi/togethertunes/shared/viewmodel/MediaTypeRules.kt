package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.ShowInfo
import kotlin.math.floor
import kotlin.math.max

// Media types and the classify question (the web's `mediatypes.ts` and `classify.ts`, docs media-types.md):
// the names and labels, the `{mediaType, show?}` body from form values with the web's error texts, the
// types an adder can choose, the form's prefill from the server's suggestion, and the lookup line
// (`jobtext.ts` `lookupText`) shown while a link is looked up. The server enforces the same rules.

/** Every media type, in the order a picker lists them (`MEDIA_TYPES`). */
val MEDIA_TYPES: List<String> = listOf(
    MediaType.UNCATEGORIZED, MediaType.MUSIC_VIDEO, MediaType.MOVIE, MediaType.SHOW, MediaType.VIDEO, MediaType.AUDIO,
)

/** The types an adder can choose: everything but `uncategorized` (`CLASSIFY_TYPES`). */
val CLASSIFY_TYPES: List<String> = MEDIA_TYPES.filter { it != MediaType.UNCATEGORIZED }

private val LABELS = mapOf(
    MediaType.AUDIO to "Audio",
    MediaType.UNCATEGORIZED to "Uncategorized Item",
    MediaType.MUSIC_VIDEO to "Music video",
    MediaType.MOVIE to "Movie",
    MediaType.SHOW to "Show episode",
    MediaType.VIDEO to "Video",
)

/** A type's label ("Show episode"); an unknown type is "Video". */
fun mediaTypeLabel(type: String?): String = LABELS[type] ?: "Video"

/** The `{mediaType, show?}` part of a body: [show] for and only for `show`. */
data class MediaTypeChoice(val mediaType: String, val show: ShowInfo? = null)

/** A body from form values, or why the values can't be sent. */
sealed class MediaTypeBody {
    data class Ok(val body: MediaTypeChoice) : MediaTypeBody()
    data class Problem(val error: String) : MediaTypeBody()
}

/**
 * The `mediaType` / `show` part of a body from form values, or an error text (`mediaTypeBody`). Show details only
 * go with type `show`: the name is required, the season is a whole number or empty, the episode a whole number.
 */
fun mediaTypeBody(type: String, showName: String, season: String, episode: String): MediaTypeBody {
    if (type !in MEDIA_TYPES) return MediaTypeBody.Problem(CHOOSE_MEDIA_TYPE)
    if (type != MediaType.SHOW) return MediaTypeBody.Ok(MediaTypeChoice(type))
    val name = showName.trim()
    if (name.isEmpty()) return MediaTypeBody.Problem(SHOW_NEEDS_NAME)
    val s = wholeNumber(season)
    if (s is Field.Invalid) return MediaTypeBody.Problem(BAD_SEASON)
    val e = wholeNumber(episode)
    if (e !is Field.Value) return MediaTypeBody.Problem(BAD_EPISODE)
    return MediaTypeBody.Ok(MediaTypeChoice(type, ShowInfo(name, (s as? Field.Value)?.n, e.n)))
}

/** The classify body from the form's values, or an error text: a type an adder can choose is required (`classifyBody`). */
fun classifyBody(type: String, showName: String, season: String, episode: String): MediaTypeBody {
    if (type !in CLASSIFY_TYPES) return MediaTypeBody.Problem(CHOOSE_KIND)
    return mediaTypeBody(type, showName, season, episode)
}

/** The classify form's values: the type ("" for none chosen) and the show fields. */
data class ClassifyFields(val mediaType: String = "", val showName: String = "", val season: String = "", val episode: String = "")

/**
 * The classify form's starting values from the server's suggestion (`classifyDefaults` with
 * `needsClassification`'s filtering): a type the adder can't choose is no suggestion, and show details only
 * prefill a show.
 */
fun classifyDefaults(s: ClassificationSuggestion?): ClassifyFields {
    val type = s?.mediaType?.takeIf { it in CLASSIFY_TYPES } ?: return ClassifyFields()
    val show = if (type == MediaType.SHOW) s.show else null
    return ClassifyFields(
        mediaType = type,
        showName = show?.name.orEmpty(),
        season = show?.season?.toString().orEmpty(),
        episode = show?.episode?.toString().orEmpty(),
    )
}

/** The classify form's starting values for a refused add. */
fun classifyDefaults(e: NeedsClassificationException): ClassifyFields = classifyDefaults(e.suggested)

/** The question of the classify dialog, naming [what] (a link, a file name) when known (`askClassification`). */
fun classifyQuestion(what: String?): String =
    (if (!what.isNullOrEmpty()) "$what: w" else "W") + "hat kind of video is this? It needs a type before it goes into a library."

const val CHOOSE_MEDIA_TYPE = "Choose a media type."
const val CHOOSE_KIND = "Choose what kind of video this is."
const val SHOW_NEEDS_NAME = "A show episode needs the show's name."
const val BAD_SEASON = "The season must be a whole number (0 or more), or empty."
const val BAD_EPISODE = "The episode must be a whole number (0 or more)."

private sealed class Field {
    object Blank : Field()
    object Invalid : Field()
    data class Value(val n: Int) : Field()
}

/** A whole number ≥ 0 of at most 7 digits from a form field, blank, or invalid. */
private fun wholeNumber(raw: String): Field {
    val s = raw.trim()
    if (s.isEmpty()) return Field.Blank
    if (s.length > 7 || !s.all { it in '0'..'9' }) return Field.Invalid
    return Field.Value(s.toInt())
}

/** A choice of the media type picker. */
data class MediaTypeOption(val type: String, val label: String)

/** The media type question's texts (uploads' type question, the server's classify question). */
object ClassifyTexts {
    const val ADD = "Add"
    const val CANCEL = "Cancel"
    const val SHOW_NAME = "Show name"
    const val SEASON = "Season"
    const val SEASON_PLACEHOLDER = "none"
    const val EPISODE = "Episode"
    const val MEDIA_TYPE = "Media type"
    const val CHOOSE = "Choose…"
    const val ADD_TO_LIBRARY = "Add to library"
    const val LEAVE_UNCATEGORIZED = "Leave uncategorized"
    const val LEAVE_HINT = "Add it without a type for now"
}

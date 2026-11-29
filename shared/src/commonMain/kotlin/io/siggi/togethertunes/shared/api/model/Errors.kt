package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The body of every API error: `{ "error": { "code", "message", … } }`. */
@Serializable
data class ApiErrorBody(val error: ApiError)

/**
 * An API error. [message] is meant for people and is shown as the server sends it. A few codes carry
 * more fields in the same object; they are here as optional fields.
 */
@Serializable
data class ApiError(
    /** `snake_case`, e.g. `item_not_found`, `needs_classification`. */
    val code: String,
    val message: String = "",
    /** `409 needs_classification`: the item to classify (and send again with `mediaType`). */
    val itemId: String? = null,
    /** `409 needs_classification`: what the server guesses the item is, when it knows something. */
    val suggested: ClassificationSuggestion? = null,
    /** `409 needs_classification` from the pre-check of `POST /api/uploads`. */
    val uploadId: String? = null,
    /** `400 invalid_link`: why (`bad_type`, `bad_url`, `duplicate`, …). */
    val reason: String? = null,
    /** `400 invalid_link`: which link of the list, when it is about one. */
    val index: Int? = null,
)

/** `suggested` of `409 needs_classification`: `{mediaType, show?: {name?, season?, episode?}}`. */
@Serializable
data class ClassificationSuggestion(
    val mediaType: String? = null,
    val show: SuggestedShow? = null,
)

/** A guessed show, where any part may be unknown. */
@Serializable
data class SuggestedShow(
    val name: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
)

/** The OAuth endpoints' errors (`/api/oauth/token`, `/api/oauth/device`): `{error, error_description}`. */
@Serializable
data class OAuthError(
    /** `invalid_request`, `invalid_grant`, `invalid_client`, `authorization_pending`, `slow_down`, … */
    val error: String,
    @SerialName("error_description") val errorDescription: String? = null,
)

/** The OAuth error codes the apps act on. */
object OAuthErrorCode {
    const val INVALID_REQUEST = "invalid_request"
    const val INVALID_GRANT = "invalid_grant"
    const val INVALID_CLIENT = "invalid_client"
    const val UNSUPPORTED_GRANT_TYPE = "unsupported_grant_type"
    const val AUTHORIZATION_PENDING = "authorization_pending"
    const val SLOW_DOWN = "slow_down"
    const val ACCESS_DENIED = "access_denied"
    const val EXPIRED_TOKEN = "expired_token"
}

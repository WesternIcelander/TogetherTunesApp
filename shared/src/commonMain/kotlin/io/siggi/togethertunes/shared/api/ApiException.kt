package io.siggi.togethertunes.shared.api

import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion

/**
 * A failed API call. Every error [ApiClient] throws is one of these (or a `CancellationException`):
 * the server's `{error:{code,message}}` with its HTTP status, or [NetworkException] when the server
 * couldn't be reached or the answer was cut off.
 *
 * [message] is meant for people and is shown as the server sends it ("Same rules as the web, enforced by
 * the server"). The subclasses are the errors the apps handle specially; any other status is a plain
 * [ApiException], to be told apart by [code].
 */
open class ApiException(
    /** The HTTP status; `0` for [NetworkException]. */
    val status: Int,
    /** The server's `snake_case` code; `http_<status>` when the body wasn't an API error. */
    val code: String,
    message: String,
    /** The whole error object, for errors that carry more than code and message. */
    val error: ApiError? = null,
    /** `Retry-After` in seconds (a header, or `retryAfter` on a stream's error line), when sent. */
    val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    override val message: String get() = super.message ?: ""

    companion object {
        /**
         * The exception for a failed answer: [status], the parsed [error] object (`null` when the body
         * wasn't an API error) and the `Retry-After` seconds. [fallbackMessage] is used without an error
         * object (the status's description).
         */
        fun of(status: Int, error: ApiError?, retryAfterSeconds: Long?, fallbackMessage: String = ""): ApiException {
            val code = error?.code ?: "http_$status"
            val message = error?.message?.takeIf { it.isNotEmpty() } ?: fallbackMessage
            if (error != null && error.code == NeedsClassificationException.CODE && error.itemId != null) {
                return NeedsClassificationException(status, message, error, error.itemId)
            }
            return when (status) {
                401 -> NotAuthenticatedException(code, message, error, retryAfterSeconds)
                403 -> ForbiddenException(code, message, error, retryAfterSeconds)
                404 -> NotFoundException(code, message, error, retryAfterSeconds)
                429 -> RateLimitedException(code, message, error, retryAfterSeconds)
                507 -> InsufficientStorageException(code, message, error, retryAfterSeconds)
                else -> ApiException(status, code, message, error, retryAfterSeconds)
            }
        }
    }
}

/**
 * `409 needs_classification`: an `uncategorized` video going into a library needs a media type first.
 * Send the add again with `mediaType` (and `show`), or for an import or upload, which went through,
 * finish with `PUT /api/library/{itemId}`.
 */
class NeedsClassificationException(
    status: Int,
    message: String,
    error: ApiError,
    /** The item to classify. */
    val itemId: String,
) : ApiException(status, CODE, message, error) {
    /** What the server guesses the item is, when it knows something. */
    val suggested: ClassificationSuggestion? get() = error?.suggested

    /** The upload, for the pre-check of `POST /api/uploads`. */
    val uploadId: String? get() = error?.uploadId

    companion object {
        const val CODE = "needs_classification"
    }
}

/** `401`: not signed in, or the token is no longer valid (`not_authenticated`). */
class NotAuthenticatedException(code: String, message: String, error: ApiError? = null, retryAfterSeconds: Long? = null) :
    ApiException(401, code, message, error, retryAfterSeconds)

/** `403`: signed in but not allowed (`forbidden`, `password_change_required`, …). */
class ForbiddenException(code: String, message: String, error: ApiError? = null, retryAfterSeconds: Long? = null) :
    ApiException(403, code, message, error, retryAfterSeconds)

/** `404`: the thing doesn't exist or isn't visible to this account (`item_not_found`, …). */
class NotFoundException(code: String, message: String, error: ApiError? = null, retryAfterSeconds: Long? = null) :
    ApiException(404, code, message, error, retryAfterSeconds)

/** `429`: too many requests (`rate_limited`, `too_many_lookups`); try again after [retryAfterSeconds]. */
class RateLimitedException(code: String, message: String, error: ApiError? = null, retryAfterSeconds: Long? = null) :
    ApiException(429, code, message, error, retryAfterSeconds)

/** `507 insufficient_storage`: the server is low on disk space; adding media is paused. */
class InsufficientStorageException(code: String, message: String, error: ApiError? = null, retryAfterSeconds: Long? = null) :
    ApiException(507, code, message, error, retryAfterSeconds)

/**
 * The server couldn't be reached, the connection broke, or the answer couldn't be read. Not from the
 * server, so the message is the app's own.
 */
class NetworkException(message: String = DEFAULT_MESSAGE, cause: Throwable? = null) :
    ApiException(0, CODE, message, cause = cause) {
    companion object {
        const val CODE = "network_error"
        const val DEFAULT_MESSAGE = "Could not reach the server"
    }
}

package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.json.Json

/**
 * The JSON configuration for everything the server sends and receives (`../plan/docs/api.md`).
 *
 * - Unknown keys are ignored: a newer server may add fields at any time ("Clients should treat
 *   unknown message types and unknown fields as no-ops").
 * - Optional fields have defaults in the models, and a `null` sent for a field that can't be null
 *   falls back to its default (`coerceInputValues`).
 * - Encoding leaves `null` fields out (`explicitNulls = false`), the way the server writes them.
 *
 * Open sets of values (media types, statuses, roles, …) are plain strings in the models, with the
 * known values as constants (e.g. [MediaType]), so a value a newer server adds never fails a parse.
 */
val ApiJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = false
}

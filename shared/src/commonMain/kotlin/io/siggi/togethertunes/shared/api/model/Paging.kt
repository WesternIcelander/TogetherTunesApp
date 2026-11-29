package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * One page of a list endpoint (`?cursor=…&limit=…` → `{items, nextCursor}`). No [nextCursor]: this
 * is the last page. Cursors are opaque; send them back as they came.
 */
@Serializable
data class CursorPage<T>(
    val items: List<T> = emptyList(),
    val nextCursor: String? = null,
)

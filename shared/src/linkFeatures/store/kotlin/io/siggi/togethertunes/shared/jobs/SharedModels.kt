package io.siggi.togethertunes.shared.jobs

import kotlinx.serialization.Serializable

// The store builds' copy of these models (PLAN.md A12): the same classes as src/linkFeatures/full/ has, with fewer
// fields (StoreBuildSourcesTest checks which). Unknown JSON fields are ignored.

/** A job row's item. */
@Serializable
data class JobItem(
    val id: String,
    /** `audio` or `video`. */
    val kind: String = "",
    val title: String = "",
    val artist: String? = null,
    /** [io.siggi.togethertunes.shared.api.model.ItemStatus]. */
    val status: String = "",
    val error: String? = null,
)

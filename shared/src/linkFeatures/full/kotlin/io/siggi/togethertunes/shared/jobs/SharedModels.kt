package io.siggi.togethertunes.shared.jobs

import kotlinx.serialization.Serializable

// The full builds' copy of the models whose JSON has fields only the link features use (PLAN.md A12, "Store builds
// with no trace of the link features"). src/linkFeatures/store/ has the same classes without those fields;
// StoreBuildSourcesTest checks that the two copies differ only in them.

/** A job row's item. */
@Serializable
data class JobItem(
    val id: String,
    /** `audio` or `video`. */
    val kind: String = "",
    val title: String = "",
    val artist: String? = null,
    /** [io.siggi.togethertunes.shared.api.model.ItemSource]. */
    val source: String = "",
    /** [io.siggi.togethertunes.shared.api.model.ItemStatus]. */
    val status: String = "",
    val error: String? = null,
)

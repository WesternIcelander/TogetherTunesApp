package io.siggi.togethertunes.shared

import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomStateYou

// The store build's copy of src/linkFeatures/full/'s Extras.kt (PLAN.md A12): the same functions, doing nothing.

internal fun RoomStateYou.withExtrasOff(): RoomStateYou = this

@Suppress("UNUSED_PARAMETER")
internal fun RoomItem.withExtrasFrom(summary: ItemSummary): RoomItem = this

/** More server calls of an account: none in this build. */
class ExtraApis

@Suppress("UNUSED_PARAMETER")
fun sessionExtraApis(session: io.siggi.togethertunes.shared.session.AccountSession): ExtraApis = ExtraApis()

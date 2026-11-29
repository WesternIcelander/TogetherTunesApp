package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * A play the app made itself (`POST /api/me/plays`, `apps.md#offline-plays`): its own UUIDv7 [id]
 * (a resent id is ignored, so a batch can be sent again safely), when it started ([playedAt], epoch ms)
 * and how long it played ([playedMs], ≥ 0). [source] is [PlaySource.APP] (local alone mode, online) or
 * [PlaySource.OFFLINE]. Never for plays in rooms: the server records those itself.
 */
@Serializable
data class ReportedPlay(
    val id: String,
    val itemId: String,
    val playedAt: Long,
    val playedMs: Long,
    val source: String,
)

/** The body of `POST /api/me/plays`: at most 500 plays. */
@Serializable
data class PlaysReport(val plays: List<ReportedPlay>)

/** The answer of `POST /api/me/plays`: how many were recorded and how many ignored (unknown item, out of range, resent). */
@Serializable
data class PlaysResult(val accepted: Int = 0, val ignored: Int = 0)

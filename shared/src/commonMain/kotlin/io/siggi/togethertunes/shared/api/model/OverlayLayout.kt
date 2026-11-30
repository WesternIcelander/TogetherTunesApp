package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/** A rectangle in output-frame pixels. */
@Serializable
data class OverlayRect(val x: Double = 0.0, val y: Double = 0.0, val width: Double = 0.0, val height: Double = 0.0)

/** The output frame's size. */
@Serializable
data class OverlayFrame(val width: Double = 1280.0, val height: Double = 720.0)

/** The QR square: its rectangle, corner radius, and the matrix (quiet zone included, `1` = a drawn module). */
@Serializable
data class OverlayQr(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val width: Double = 0.0,
    val height: Double = 0.0,
    val radius: Double = 0.0,
    val modules: Int = 0,
    val modulePx: Double = 0.0,
    val quietZone: Int = 0,
    val rows: List<String> = emptyList(),
)

/** The text backdrop's rectangle and corner radius. */
@Serializable
data class OverlayBackdrop(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val width: Double = 0.0,
    val height: Double = 0.0,
    val radius: Double = 0.0,
)

/** The "Requests at …" text: font, size, where its baseline starts, and its advance width on the stream. */
@Serializable
data class OverlayText(
    val value: String = "",
    val font: String = "",
    val bold: Boolean = true,
    val size: Double = 0.0,
    val x: Double = 0.0,
    val baseline: Double = 0.0,
    val advance: Double = 0.0,
    val backdrop: OverlayBackdrop = OverlayBackdrop(),
)

/** The overlay's colours as CSS `rgba(r, g, b, a)` ([io.siggi.togethertunes.shared.viewmodel.parseCssRgba]). */
@Serializable
data class OverlayColors(
    val backdrop: String = "rgba(0, 0, 0, 0.6902)",
    val modules: String = "rgba(255, 255, 255, 1)",
    val text: String = "rgba(255, 255, 255, 1)",
)

/**
 * `GET /api/rooms/{id}/overlay/layout` (`../plan/docs/api.md`, `overlay.md#the-web-players-copy`): the stream's QR
 * overlay in output-frame coordinates, for drawing it over the Now Playing View exactly where the stream shows it.
 * [url] is the room's short link, never a stream token.
 */
@Serializable
data class OverlayLayout(
    val version: Int = 0,
    /** The room's overlay mode: `off`, `always` or `idleOnly`. */
    val mode: String = "off",
    /** The server's overlay switch. */
    val enabled: Boolean = false,
    /** Show QR code is offered: the switch on, the mode not `off`, not an alone room. */
    val available: Boolean = false,
    val frame: OverlayFrame = OverlayFrame(),
    val corner: String = "br",
    val url: String = "",
    val bounds: OverlayRect = OverlayRect(),
    val qr: OverlayQr = OverlayQr(),
    val text: OverlayText = OverlayText(),
    val colors: OverlayColors = OverlayColors(),
)

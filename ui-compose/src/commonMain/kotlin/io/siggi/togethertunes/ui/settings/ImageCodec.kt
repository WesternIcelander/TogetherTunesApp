package io.siggi.togethertunes.ui.settings

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.siggi.togethertunes.shared.viewmodel.AvatarCrop
import io.siggi.togethertunes.shared.viewmodel.Crop

/** A picked file as a picture (the photo's orientation applied where the platform knows it); null when it isn't one. */
internal expect fun decodePicture(bytes: ByteArray): ImageBitmap?

/** [image] as PNG bytes. */
internal expect fun encodePng(image: ImageBitmap): ByteArray

/** Whether the platform is used by touch first (Android): "double-tap" rather than "double-click". */
internal expect val touchFirst: Boolean

/** The chosen square of [image], at [AvatarCrop.uploadSize] pixels (at most 512), as the web's canvas draws it. */
internal fun cropPicture(image: ImageBitmap, c: Crop): ImageBitmap {
    val size = AvatarCrop.uploadSize(c)
    val out = ImageBitmap(size, size)
    Canvas(out).drawImageRect(
        image,
        srcOffset = IntOffset(c.x, c.y),
        srcSize = IntSize(c.size, c.size),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(size, size),
        paint = Paint().apply { filterQuality = FilterQuality.High },
    )
    return out
}

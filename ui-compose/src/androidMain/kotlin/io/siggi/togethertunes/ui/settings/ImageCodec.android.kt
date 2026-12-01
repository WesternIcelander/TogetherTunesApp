package io.siggi.togethertunes.ui.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** ImageDecoder (Android 9+) applies the photo's EXIF orientation, as the web's <img> does; older Android decodes it as stored. */
internal actual fun decodePicture(bytes: ByteArray): ImageBitmap? = try {
    val bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
    bitmap?.takeIf { it.width > 0 && it.height > 0 }?.asImageBitmap()
} catch (_: Exception) {
    null
}

internal actual fun encodePng(image: ImageBitmap): ByteArray {
    val out = ByteArrayOutputStream()
    image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, out)
    return out.toByteArray()
}

internal actual val touchFirst: Boolean = true

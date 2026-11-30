package io.siggi.togethertunes.android.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import io.siggi.togethertunes.shared.viewmodel.artworkTypeOf
import io.siggi.togethertunes.ui.library.ImagePicker
import io.siggi.togethertunes.ui.library.PickedImage

/**
 * Replace artwork's picker on Android: the system photo picker (images only; on devices without it the platform
 * falls back to the documents picker, so files work too). The type and size come from the content resolver.
 */
@Composable
fun rememberAndroidImagePicker(): ImagePicker {
    val context = LocalContext.current.applicationContext
    val pending = remember { arrayOfNulls<(PickedImage?) -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val done = pending[0] ?: return@rememberLauncherForActivityResult
        pending[0] = null
        done(uri?.let { picked(context, it) })
    }
    return remember(launcher) {
        ImagePicker { onPicked ->
            pending[0] = onPicked
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }
}

private fun picked(context: Context, uri: Uri): PickedImage {
    val resolver = context.contentResolver
    var name = ""
    var size = -1L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val s = c.getColumnIndex(OpenableColumns.SIZE)
            if (n >= 0 && !c.isNull(n)) name = c.getString(n)
            if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
        }
    }
    val type = resolver.getType(uri) ?: artworkTypeOf(name)
    val read: suspend () -> ByteArray = { resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0) }
    // An unknown size (-1) is checked again on the bytes read.
    return PickedImage(name, type, if (size < 0) 1 else size, read)
}

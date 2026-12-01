package io.siggi.togethertunes.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.siggi.togethertunes.shared.viewmodel.AvatarCrop
import io.siggi.togethertunes.shared.viewmodel.Crop
import io.siggi.togethertunes.shared.viewmodel.CropGrab
import io.siggi.togethertunes.shared.viewmodel.CropKey
import io.siggi.togethertunes.shared.viewmodel.SettingsRules as R
import kotlin.math.roundToInt

// The profile picture's crop (the web's avatarui.ts crop modal, ui.md#profile-pictures): the whole picture scaled to
// fit, a square on it (drag inside to move, drag a corner to resize, arrows / Shift+arrows on the focused square), the
// outside dimmed, and a live circular preview. Save uploads the square (at most 512 px) as PNG. The maths is the shared
// AvatarCrop's.

/** The crop dialog for [image]; [onSave] gets the chosen square, [error] is a failed upload's message (it stays open). */
@Composable
fun AvatarCropDialog(image: ImageBitmap, error: String?, busy: Boolean, onCancel: () -> Unit, onSave: (Crop) -> Unit) {
    val iw = image.width
    val ih = image.height
    var crop by remember(image) { mutableStateOf(AvatarCrop.initialCrop(iw, ih)) }
    Dialog(onDismissRequest = { if (!busy) onCancel() }) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp, modifier = Modifier.widthIn(max = 640.dp).testTag("crop.dialog")) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(R.PROFILE_PICTURE, style = MaterialTheme.typography.headlineSmall)
                Text(R.CROP_HINT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                    CropStage(image, crop, { crop = it }, Modifier.weight(1f, fill = false))
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CirclePreview(image, crop)
                        Text(R.PREVIEW, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("crop.error")) }
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onCancel, enabled = !busy, modifier = Modifier.testTag("crop.cancel")) { Text(R.CANCEL) }
                    Button(onClick = { onSave(AvatarCrop.clampCrop(crop, iw, ih)) }, enabled = !busy, modifier = Modifier.testTag("crop.save")) { Text(R.SAVE) }
                }
            }
        }
    }
}

/** The picture scaled to fit with the square on it. */
@Composable
private fun CropStage(image: ImageBitmap, crop: Crop, onCrop: (Crop) -> Unit, modifier: Modifier) {
    val iw = image.width
    val ih = image.height
    val density = LocalDensity.current
    val boxPx = with(density) { 360.dp.toPx() }
    val padPx = with(density) { 12.dp.toPx() }
    val scale = AvatarCrop.fitScale(iw, ih, boxPx.toDouble(), boxPx.toDouble())
    val w = (iw * scale).toFloat()
    val h = (ih * scale).toFloat()
    val current by rememberUpdatedState(crop)
    val set by rememberUpdatedState(onCrop)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val text = AvatarCrop.cropText(crop, iw, ih)
    Canvas(
        modifier
            .size(with(density) { (w + 2 * padPx).toDp() }, with(density) { (h + 2 * padPx).toDp() })
            .focusRequester(focus)
            .focusable()
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                val k = when (ev.key) {
                    Key.DirectionLeft -> CropKey.LEFT
                    Key.DirectionRight -> CropKey.RIGHT
                    Key.DirectionUp -> CropKey.UP
                    Key.DirectionDown -> CropKey.DOWN
                    else -> return@onKeyEvent false
                }
                set(AvatarCrop.keyCrop(current, k, ev.isShiftPressed, iw, ih))
                true
            }
            .pointerInput(image, scale) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val grab = (if (down.type == PointerType.Touch) AvatarCrop.GRAB_TOUCH else AvatarCrop.GRAB_MOUSE) * density.density
                    val what = AvatarCrop.hitTest(current, scale, (down.position.x - padPx).toDouble(), (down.position.y - padPx).toDouble(), grab)
                        ?: return@awaitEachGesture
                    down.consume()
                    focus.requestFocus()
                    val start = current
                    var dx = 0f
                    var dy = 0f
                    drag(down.id) { change ->
                        val d = change.positionChange()
                        dx += d.x
                        dy += d.y
                        change.consume()
                        val sx = dx / scale
                        val sy = dy / scale
                        set(
                            when (what) {
                                CropGrab.Move -> AvatarCrop.moveCrop(start, sx, sy, iw, ih)
                                is CropGrab.Corner -> AvatarCrop.resizeCorner(start, what.corner, sx, sy, iw, ih)
                            },
                        )
                    }
                }
            }
            .semantics {
                contentDescription = R.CROP_HINT
                stateDescription = text
            }
            .testTag("crop.stage"),
    ) {
        drawImage(image, dstOffset = IntOffset(padPx.roundToInt(), padPx.roundToInt()), dstSize = IntSize(w.roundToInt(), h.roundToInt()))
        val left = padPx + (crop.x * scale).toFloat()
        val top = padPx + (crop.y * scale).toFloat()
        val size = (crop.size * scale).toFloat()
        val dim = Color.Black.copy(alpha = 0.5f)
        // The outside dimmed: above, below, left and right of the square.
        drawRect(dim, Offset(padPx, padPx), Size(w, top - padPx))
        drawRect(dim, Offset(padPx, top + size), Size(w, padPx + h - top - size))
        drawRect(dim, Offset(padPx, top), Size(left - padPx, size))
        drawRect(dim, Offset(left + size, top), Size(padPx + w - left - size, size))
        drawRect(Color.White, Offset(left, top), Size(size, size), style = Stroke(width = 2.dp.toPx()))
        val handle = 10.dp.toPx()
        for ((cx, cy) in listOf(left to top, left + size to top, left to top + size, left + size to top + size)) {
            drawRect(Color.White, Offset(cx - handle / 2, cy - handle / 2), Size(handle, handle))
        }
    }
}

/** The chosen square as it will show: in a circle. */
@Composable
private fun CirclePreview(image: ImageBitmap, crop: Crop) {
    Canvas(Modifier.size(96.dp).clip(CircleShape).testTag("crop.preview")) {
        drawImage(
            image,
            srcOffset = IntOffset(crop.x, crop.y),
            srcSize = IntSize(crop.size, crop.size),
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        )
    }
}

package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.ArtworkState
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import io.siggi.togethertunes.shared.viewmodel.DetailField
import io.siggi.togethertunes.shared.viewmodel.DetailsInput
import io.siggi.togethertunes.shared.viewmodel.FIND_VIDEO_TITLE
import io.siggi.togethertunes.shared.viewmodel.ItemAction
import io.siggi.togethertunes.shared.viewmodel.ItemEditState
import io.siggi.togethertunes.shared.viewmodel.ItemLoad
import io.siggi.togethertunes.shared.viewmodel.ItemPageState
import io.siggi.togethertunes.shared.viewmodel.ItemPageViewModel
import io.siggi.togethertunes.shared.viewmodel.ItemPageViewModel.Companion as I
import io.siggi.togethertunes.shared.viewmodel.ItemPlayerState
import io.siggi.togethertunes.shared.viewmodel.ItemProcessing
import io.siggi.togethertunes.shared.viewmodel.ItemQuestion
import io.siggi.togethertunes.shared.viewmodel.ItemTools
import io.siggi.togethertunes.shared.viewmodel.ItemTools.Companion as T
import io.siggi.togethertunes.shared.viewmodel.ItemToolsState
import io.siggi.togethertunes.shared.viewmodel.LINK_TYPES
import io.siggi.togethertunes.shared.viewmodel.LinkEditorState
import io.siggi.togethertunes.shared.viewmodel.LinkRow
import io.siggi.togethertunes.shared.viewmodel.LookupState
import io.siggi.togethertunes.shared.viewmodel.OPEN_IN_BROWSER
import io.siggi.togethertunes.shared.viewmodel.TrimPartState
import io.siggi.togethertunes.shared.viewmodel.TrimPreview
import io.siggi.togethertunes.shared.viewmodel.VIDEO_PREVIEW_LABEL
import io.siggi.togethertunes.shared.viewmodel.VIDEO_USE_LABEL
import io.siggi.togethertunes.shared.viewmodel.VideoSearchState
import io.siggi.togethertunes.shared.viewmodel.closeVideoSearch
import io.siggi.togethertunes.shared.viewmodel.linkTypeLabel
import io.siggi.togethertunes.shared.viewmodel.mediaTypeLabel
import io.siggi.togethertunes.shared.viewmodel.pickVideo
import io.siggi.togethertunes.shared.viewmodel.playIcon
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.FrameIcons
import io.siggi.togethertunes.ui.icons.TTIcon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The item page's link feature parts (Find a music video, Open in browser), full builds only (PLAN.md A12).

/** The item page's dialogs of this build: Find a music video. */
@Composable
internal fun ItemPageExtraDialogs(t: ItemToolsState, vm: ItemPageViewModel) {
    t.extras.videoSearch?.let { VideoSearchDialog(it, vm.tools) }
}

/** The item page's buttons of this build: Open in browser (the source's page, for an item fetched from a link). */
@Composable
internal fun ItemPageExtraButtons(s: ItemPageState) {
    val uri = LocalUriHandler.current
    s.extras.sourceUrl?.let { url ->
        TextButton(
            onClick = {
                try {
                    uri.openUri(url)
                } catch (_: Exception) {
                    // No browser to open it with.
                }
            },
            modifier = Modifier.testTag("item.openInBrowser"),
        ) { Text(OPEN_IN_BROWSER) }
    }
}

/** Find a music video's dialog: "Searching…", then a row per candidate with its still, Open in browser and Use this video. */
@Composable
fun VideoSearchDialog(d: VideoSearchState, tools: ItemTools) {
    val env = LocalItemToolsEnv.current
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = tools::closeVideoSearch,
        title = { Text(FIND_VIDEO_TITLE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolMuted(d.songTitle, "item.videoSearch.song")
                d.status?.let { Text(it, modifier = Modifier.testTag("item.videoSearch.status")) }
                for (c in d.candidates) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("item.videoSearch.row." + c.videoId)) {
                        env.thumbnail(c.thumbnailUrl, Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).testTag("item.videoSearch.thumb." + c.videoId))
                        Column(Modifier.weight(1f)) {
                            Text(c.title, fontWeight = FontWeight.SemiBold)
                            if (c.detail.isNotEmpty()) Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { openItemUrl(uri, c.watchUrl) }, modifier = Modifier.testTag("item.videoSearch.open." + c.videoId)) { Text(VIDEO_PREVIEW_LABEL) }
                                OutlinedButton(onClick = { tools.pickVideo(c.videoId) }, enabled = !d.picking, modifier = Modifier.testTag("item.videoSearch.use." + c.videoId)) {
                                    Text(VIDEO_USE_LABEL)
                                }
                            }
                        }
                    }
                }
                d.error?.let { ToolError(it, "item.videoSearch.error") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = tools::closeVideoSearch, modifier = Modifier.testTag("item.videoSearch.cancel")) { Text(T.CANCEL) } },
        modifier = Modifier.widthIn(max = 640.dp).testTag("item.videoSearch"),
    )
}

package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.siggi.togethertunes.shared.viewmodel.DropMode
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.LibraryRow
import io.siggi.togethertunes.shared.viewmodel.OnlineAction
import io.siggi.togethertunes.shared.viewmodel.OnlineResults
import io.siggi.togethertunes.shared.viewmodel.OnlineResultsState
import io.siggi.togethertunes.shared.viewmodel.OnlineRow
import io.siggi.togethertunes.shared.viewmodel.OnlineSearchTexts
import io.siggi.togethertunes.shared.viewmodel.SearchDropState
import io.siggi.togethertunes.shared.viewmodel.SearchDropViewModel
import io.siggi.togethertunes.shared.viewmodel.SearchTexts
import io.siggi.togethertunes.shared.viewmodel.SongEffect
import io.siggi.togethertunes.shared.viewmodel.SongInteractions
import io.siggi.togethertunes.shared.viewmodel.SongInteractions.Companion as S
import io.siggi.togethertunes.shared.viewmodel.act
import io.siggi.togethertunes.shared.viewmodel.backToLibrary
import io.siggi.togethertunes.shared.viewmodel.searchOnline
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.ui.songTitleColor

// Search online's parts of the search (the dropdown's Search online and online results, the search screen's
// Online results section), full builds only (PLAN.md A12).

/** The dropdown's top: Search online in the library results (for those who may), "← Library results" in the online ones. */
@Composable
internal fun SearchDropTop(drop: SearchDropViewModel, s: SearchDropState) {
    if (s.mode == DropMode.EXTRA) {
        TextButton(onClick = drop::backToLibrary, modifier = Modifier.padding(horizontal = 8.dp).testTag("search.drop.back")) {
            Text(SearchTexts.LIBRARY_RESULTS)
        }
    } else if (s.extras.canSearchOnline) {
        OutlinedButton(onClick = drop::searchOnline, modifier = Modifier.padding(horizontal = 12.dp).testTag("search.drop.online")) {
            Text(OnlineSearchTexts.SEARCH_ONLINE)
        }
    }
}

/** The dropdown's online results (its other mode): the status, the rows, and the error or what the last action did. */
@Composable
internal fun SearchDropExtraResults(drop: SearchDropViewModel, s: SearchDropState, wide: Boolean) {
    val results = drop.extras.online ?: return
    val online by results.state.collectAsState()
    if (online.status.isNotEmpty()) Muted(online.status, Modifier.testTag("search.drop.status"))
    for ((i, row) in online.rows.withIndex()) {
        OnlineRowView(
            row, online, i == s.active, wide,
            onAct = { a -> drop.act(row, a) },
            onClick = { results.click(row) },
            tag = "search.drop.online.$i",
        )
    }
    val notice = online.notice
    when {
        online.error != null -> SearchErrorText(online.error!!, "search.drop.error")
        online.noticeError && notice != null -> SearchErrorText(notice, "search.drop.error")
        notice != null -> Muted(notice, Modifier.testTag("search.drop.notice"))
    }
}

/** The search screen's own sections of this build: Online results under the library results. */
@Composable
internal fun rememberListExtraItems(vm: LibraryListViewModel?, wide: Boolean): LazyListScope.() -> Unit {
    val online = vm?.extras?.online ?: return {}
    val state by online.state.collectAsState()
    return { if (online.allowed) onlineResultsItems(state, online, wide) }
}

/**
 * An online result: its still, title, "uploader · length", **Open in browser** and the actions ([state]'s, the
 * same for every row; Add to Queue disabled while it runs). [onClick] is a click on the row itself (a double-click
 * adds it where Add to Queue is shown).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnlineRowView(
    row: OnlineRow,
    state: OnlineResultsState,
    active: Boolean,
    wide: Boolean,
    onAct: (OnlineAction) -> Unit,
    onClick: () -> Unit,
    tag: String,
) {
    val uri = LocalUriHandler.current
    val env = LocalItemToolsEnv.current
    Row(
        Modifier.fillMaxWidth()
            .background(if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f))
            .combinedClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        env.thumbnail(row.thumbnail, Modifier.width(if (wide) 128.dp else 112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)))
        Column(Modifier.weight(1f)) {
            Text(row.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("$tag.title"))
            if (row.detail.isNotEmpty()) {
                Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("$tag.detail"))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { openUrl(uri, row.url) }, modifier = Modifier.testTag("$tag.open")) { Text(row.preview) }
                for (a in state.actions) {
                    OutlinedButton(
                        onClick = { onAct(a) },
                        enabled = a != OnlineAction.ADD_TO_QUEUE || row.videoId !in state.busy,
                        modifier = Modifier.testTag("$tag." + a.name.lowercase()),
                    ) { Text(a.label) }
                }
            }
        }
    }
}

/**
 * The search screen's **Online results** section ([state] of [online]): the heading, "Searching online…" / "Nothing
 * found online." / the error (the server's, e.g. the hourly limit), the rows and what the last action did.
 */
fun LazyListScope.onlineResultsItems(state: OnlineResultsState, online: OnlineResults, wide: Boolean) {
    item(key = "online.title") {
        Text(
            OnlineSearchTexts.ONLINE_RESULTS,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = if (wide) 8.dp else 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp)
                .semantics { heading() }.testTag("online.title"),
        )
    }
    if (state.status.isNotEmpty()) item(key = "online.status") { Muted(state.status, Modifier.testTag("online.status")) }
    state.error?.let { e -> item(key = "online.error") { SearchErrorText(e, "online.error") } }
    state.notice?.let { n ->
        item(key = "online.notice") { if (state.noticeError) SearchErrorText(n, "online.notice") else Muted(n, Modifier.testTag("online.notice")) }
    }
    itemsIndexed(state.rows, key = { _, r -> "online:" + r.videoId }) { i, row ->
        OnlineRowView(row, state, active = false, wide = wide, onAct = { a -> online.act(row, a) }, onClick = { online.click(row) }, tag = "online.row.$i")
    }
}

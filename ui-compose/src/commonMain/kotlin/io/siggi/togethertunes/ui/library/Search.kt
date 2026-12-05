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
import io.siggi.togethertunes.shared.viewmodel.LibraryRow
import io.siggi.togethertunes.shared.viewmodel.SearchDropViewModel
import io.siggi.togethertunes.shared.viewmodel.SearchTexts
import io.siggi.togethertunes.shared.viewmodel.SongEffect
import io.siggi.togethertunes.shared.viewmodel.SongInteractions
import io.siggi.togethertunes.shared.viewmodel.SongInteractions.Companion as S
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.ui.songTitleColor

// The search (ui.md "Header search"; the web's `searchbox.ts`, `ytrows.ts` and the search page's online section)
// on the shared SearchDropViewModel and OnlineResults: the search field with its results dropdown (the wide
// header's field and the narrow Search tab's bar), and the search screen's **Online results** section under the
// library results (LibraryList.kt draws those). In the dropdown ↑/↓ move through the rows, Enter opens the marked
// row (an online row's watch page in the browser) or the search screen, Escape closes it; a click opens a library
// row (after the lists' wait where a double-click adds it to the room open here), right-click, long press or ⋯
// give its song menu. Online rows show their still, title, "uploader · length", Open in browser and their actions.

/**
 * The search field ([tag]) with [drop]'s results dropdown under it. [shown] is the search screen's query (the
 * field shows it there); without a [drop], Enter opens the search screen through [search].
 */
@Composable
fun SearchFieldWithDrop(
    drop: SearchDropViewModel?,
    shown: String,
    search: (String) -> Unit,
    cover: CoverImage,
    wide: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
) {
    var text by remember(shown) { mutableStateOf(shown) }
    val uri = LocalUriHandler.current
    var height by remember { mutableIntStateOf(0) }
    var width by remember { mutableIntStateOf(0) }
    val state = drop?.state?.collectAsState()?.value
    fun enter() {
        if (drop == null) {
            search(text)
            return
        }
        (drop.enter() as? SongEffect.OpenUrl)?.let { openUrl(uri, it.url) }
    }
    Box(modifier) {
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it.take(200)
                drop?.input(text)
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).onSizeChanged { height = it.height; width = it.width }.testTag(tag)
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val open = state?.open == true
                    when (e.key) {
                        Key.Enter, Key.NumPadEnter -> {
                            enter()
                            true
                        }
                        Key.DirectionDown -> open.also { if (it) drop?.move(1) }
                        Key.DirectionUp -> open.also { if (it) drop?.move(-1) }
                        Key.Escape -> (open || drop?.pending == true).also { if (it) drop?.escape() }
                        else -> false
                    }
                },
            singleLine = true,
            placeholder = { Text(T.SEARCH) },
            leadingIcon = { TTIcon(IconName.SEARCH, contentDescription = null, size = 20.dp) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { enter() }),
            shape = RoundedCornerShape(24.dp),
        )
        if (drop != null && state?.open == true) {
            Popup(
                offset = IntOffset(0, height + 4),
                onDismissRequest = drop::close,
                properties = PopupProperties(focusable = false, dismissOnClickOutside = true),
            ) {
                val w = with(LocalDensity.current) { width.toDp() }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    tonalElevation = 3.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier.width(if (wide) w.coerceAtLeast(360.dp) else w).testTag("search.drop"),
                ) {
                    SearchDropdown(drop, cover, wide)
                }
            }
        }
    }
}

/** The dropdown's content: the top bar, the status, the rows, the notice and See all results. */
@Composable
fun SearchDropdown(drop: SearchDropViewModel, cover: CoverImage, wide: Boolean) {
    val s by drop.state.collectAsState()
    val songs by drop.songs.state.collectAsState()
    Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        // Top: the build's own buttons (another kind of results, and back from it).
        SearchDropTop(drop, s)
        if (s.mode == DropMode.LIBRARY) {
            if (s.status.isNotEmpty()) Muted(s.status, Modifier.testTag("search.drop.status"))
            for ((i, row) in s.rows.withIndex()) DropLibraryRow(drop, row, i, i == s.active, cover, wide)
            val error = s.error ?: songs.error
            val notice = songs.notice
            when {
                error != null -> SearchErrorText(error, "search.drop.error")
                notice != null -> Muted(notice, Modifier.testTag("search.drop.notice"))
            }
        } else {
            SearchDropExtraResults(drop, s, wide)
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))
        TextButton(onClick = drop::seeAll, modifier = Modifier.padding(horizontal = 8.dp).testTag("search.drop.all")) { Text(SearchTexts.SEE_ALL) }
    }
}

/** A library row of the dropdown: cover, title, artist and ⋯; the click, right-click and long press. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DropLibraryRow(drop: SearchDropViewModel, row: LibraryRow, index: Int, active: Boolean, cover: CoverImage, wide: Boolean) {
    val songs = drop.songs
    Box {
        Row(
            Modifier.fillMaxWidth()
                .background(if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f))
                .pointerInput(row.key) {
                    // A right-click opens the song menu (the primary button's clicks are the clickable's).
                    awaitEachGesture {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) {
                            e.changes.forEach { it.consume() }
                            songs.openMenu(row)
                        }
                    }
                }
                .combinedClickable(onClick = { drop.clickRow(index) }, onLongClick = { songs.openMenu(row) })
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                .testTag("search.drop.row.$index"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(row.coverUrl, 40.dp, row.coverKind)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = songTitleColor(row.itemId))
                if (row.subtitle.isNotEmpty()) {
                    Text(row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { songs.openMenu(row) }, modifier = Modifier.semantics { contentDescription = S.moreFor(row.title) }
                .testTag("search.drop.more.$index")) {
                TTIcon(IconName.MORE, contentDescription = null, size = 20.dp)
            }
        }
        DropSongMenu(drop, row, wide)
    }
}

/** The library row's song menu (as in the lists, without Select), while it is the open one. */
@Composable
private fun DropSongMenu(drop: SearchDropViewModel, row: LibraryRow, wide: Boolean) {
    val songs: SongInteractions = drop.songs
    val menu = songs.state.collectAsState().value.menu?.takeIf { it.key == row.key }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val share = io.siggi.togethertunes.ui.rooms.rememberShareText()
    DropdownMenu(expanded = menu != null, onDismissRequest = songs::closeMenu, modifier = Modifier.testTag("search.drop.menu")) {
        for ((i, entry) in menu?.entries.orEmpty().withIndex()) {
            DropdownMenuItem(
                text = { Text(entry.label) },
                onClick = {
                    when (val effect = drop.choose(entry, wide)) {
                        is SongEffect.Copy -> songs.copied(
                            try {
                                clipboard.setText(AnnotatedString(effect.text))
                                true
                            } catch (_: Exception) {
                                false
                            },
                        )
                        is SongEffect.OpenUrl -> openUrl(uri, effect.url)
                        is SongEffect.Share -> share?.invoke(effect.text)
                        null -> Unit
                    }
                },
                modifier = Modifier.testTag("search.drop.menu.$i"),
            )
        }
    }
}

@Composable
internal fun SearchErrorText(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(tag))
}

internal fun openUrl(uri: UriHandler, url: String) {
    try {
        uri.openUri(url)
    } catch (_: Exception) {
        // No browser to open it with.
    }
}

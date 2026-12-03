package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.viewmodel.DropTarget
import io.siggi.togethertunes.ui.dnd.LocalAppDrag
import io.siggi.togethertunes.ui.dnd.dropPart
import io.siggi.togethertunes.ui.dnd.rememberDropZone
import io.siggi.togethertunes.ui.songTitleColor
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.LibraryListState
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel.Companion as L
import io.siggi.togethertunes.shared.viewmodel.LibraryRow
import io.siggi.togethertunes.shared.viewmodel.ListLoad
import io.siggi.togethertunes.shared.viewmodel.SongInteractionState
import io.siggi.togethertunes.shared.viewmodel.SongInteractions
import io.siggi.togethertunes.shared.viewmodel.SortColumn
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.shared.offline.OfflineItemStatus
import io.siggi.togethertunes.shared.viewmodel.OfflineBadge
import io.siggi.togethertunes.shared.viewmodel.OfflineToggle
import kotlinx.coroutines.flow.StateFlow

// The library lists in the middle (the web's `libview.ts`; ui.md "Layout (desktop)" and "Mobile"): the header
// (title, summary, the playlist's cover), "Loading…", the failure with Try again, the empty text, the rows and
// Load more. Wide: a table with #, cover, title / artist, album, date added and time, with sortable headings
// (not for a show's episodes). Narrow: number, cover, title and artist (the web hides the headings there).
// The Shows overview lists the shows; one show has its seasons as headings. What it shows is the shared
// LibraryListViewModel's. The song interactions are its SongInteractions' (SongRows.kt): a click on a title
// opens the item after 300 ms, double-click / double-tap adds the song, Shift / Ctrl / Cmd-click multi-selects
// (wide), the Select mode has checkboxes (narrow), and the song menu opens on right-click, long press and ⋯.

/** What the list's controls do ([LibraryListViewModel] and the frame's navigation in the app). */
interface LibraryListActions {
    fun navigate(route: Route)
    fun sortBy(column: SortColumn)
    fun loadMore()
    fun retry()

    /** The rows' interactions (null: the rows only open their items). */
    val songs: SongInteractions? get() = null

    /** The playlist's rows [keys] dropped before [before] (null: at the end). */
    fun moveEntries(keys: List<String>, before: String?) = Unit

    /** The rows a drag starting on [key] carries. */
    fun dragKeys(key: String): List<String> = listOf(key)

    /** What a drag starting on the row [key] carries across the frame (null: it doesn't drag out). */
    fun dragPayload(key: String): io.siggi.togethertunes.shared.viewmodel.DragPayload.Items? = null

    /** The links a drag starting on [key] carries to other apps. */
    fun dragLinks(key: String): List<String> = emptyList()

    /** The titles of what a drag starting on [key] carries. */
    fun dragTitles(key: String): List<String> = emptyList()

    /** "+ Add from link". */
    fun addFromLink() = Unit

    /** "+ Upload files": the picked [files]. */
    fun uploadFiles(files: List<io.siggi.togethertunes.shared.upload.UploadSource>) = Unit

    /** The list's "Available offline" switch (null: none here; PLAN.md A10). */
    val availableOffline: StateFlow<OfflineToggle?>? get() = null

    /** The items of the account's offline playlists, for the rows' badges (null: none). */
    val offlineItems: StateFlow<Map<String, OfflineItemStatus>>? get() = null

    /** The switch turned [on] or off. */
    fun setAvailableOffline(on: Boolean) = Unit

    /** The switch's video option. */
    fun setOfflineVideo(video: Boolean) = Unit
}

/** [vm]'s actions, with [navigate] the frame's. */
fun libraryListActions(vm: LibraryListViewModel, navigate: (Route) -> Unit): LibraryListActions = object : LibraryListActions {
    override fun navigate(route: Route) = navigate(route)
    override fun sortBy(column: SortColumn) = vm.sortBy(column)
    override fun loadMore() = vm.loadMore()
    override fun retry() = vm.retry()
    override val songs: SongInteractions get() = vm.songs
    override fun moveEntries(keys: List<String>, before: String?) = vm.moveEntries(keys, before)
    override fun dragKeys(key: String): List<String> = vm.dragKeys(key)
    override fun dragPayload(key: String) = vm.dragPayload(key)
    override fun dragLinks(key: String): List<String> = vm.dragLinks(key)
    override fun dragTitles(key: String): List<String> = vm.dragTitles(key)
    override fun addFromLink() = vm.addFromLink()
    override fun uploadFiles(files: List<io.siggi.togethertunes.shared.upload.UploadSource>) = vm.uploadFiles(files)
    override val availableOffline: StateFlow<OfflineToggle?> get() = vm.availableOffline
    override val offlineItems: StateFlow<Map<String, OfflineItemStatus>> get() = vm.offlineItems
    override fun setAvailableOffline(on: Boolean) = vm.setAvailableOffline(on)
    override fun setOfflineVideo(video: Boolean) = vm.setOfflineVideo(video)
}

/**
 * The drag that reorders an own playlist's rows while it is in its own order ([LibraryListState.canReorder]) and
 * not in the Select mode; null otherwise. [list] scrolls near its edges while a row is dragged.
 */
@Composable
fun rememberEntryReorder(state: LibraryListState, songs: SongInteractionState, actions: LibraryListActions, list: LazyListState): ReorderState? {
    val reorder = rememberReorderState(list)
    if (!state.canReorder || songs.selecting || actions.songs == null) {
        if (reorder.dragging != null) reorder.cancel()
        return null
    }
    reorder.keys = state.rows.map { it.key }
    reorder.onDrop = { moved, before -> actions.moveEntries(moved, before) }
    return reorder
}

/** The wide layout's list for [vm]: its own scrolling column, the header first, and the selection bar below it. */
@Composable
fun LibraryListScreen(vm: LibraryListViewModel, navigate: (Route) -> Unit, cover: CoverImage, modifier: Modifier = Modifier) {
    val state by vm.state.collectAsState()
    val songState by vm.songs.state.collectAsState()
    // The search screen's Online results section.
    val online = vm.online
    val onlineState = online?.state?.collectAsState()?.value
    // Remembered: a new actions object would make every row recompose (the rows' lambdas capture it).
    val actions = remember(vm, navigate) { libraryListActions(vm, navigate) }
    val list = rememberLazyListState()
    val reorder = rememberEntryReorder(state, songState, actions, list)
    // An own playlist takes songs, files and links at a position; a library view files and links (the shared rules).
    val zone = rememberDropZone(LocalAppDrag.current, DropTarget.List(state.route), reorder)
    Column(modifier.fillMaxSize().testTag("list.screen")) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // The table's columns for the middle's width: the optional ones go before the title gets too narrow.
            val padding = listPadding(maxWidth)
            val columns = wideColumns(maxWidth - padding * 2, more = actions.songs != null)
            LazyColumn(
                Modifier.fillMaxSize().let { m -> reorder?.let { m.reorderContainer(it) } ?: m }.dropPart(zone),
                state = list,
                contentPadding = PaddingValues(padding),
            ) {
                // A middle too narrow for the cover beside the title (a tablet in portrait): the cover above it.
                val stacked = maxWidth < STACKED_HEADER_BELOW
                item(key = "list.header") { ListHeader(state, actions, cover, wide = true, showTitle = true, songState, stacked) }
                libraryListItems(state, actions, cover, wide = true, songState, reorder, columns)
                if (!StoreBuild.enabled && online != null && onlineState != null && online.allowed) onlineResultsItems(onlineState, online, wide = true)
            }
        }
        SongSelectionBar(songState, vm.songs)
    }
    SongDialogs(songState, vm.songs)
}

/**
 * The list's rows and states in a lazy list (the narrow layout puts them under its own large title, so the
 * header here shows the title only with [showTitle]). [songs] is what the rows' interactions show.
 */
fun LazyListScope.libraryListItems(
    state: LibraryListState,
    actions: LibraryListActions,
    cover: CoverImage,
    wide: Boolean,
    songs: SongInteractionState = SongInteractionState(),
    /** An own playlist's rows drag into a new order ([rememberEntryReorder]). */
    reorder: ReorderState? = null,
    /** The wide table's columns ([wideColumns]). */
    columns: WideColumns = WideColumns.ALL,
) {
    songs.notice?.let { n -> item(key = "list.notice") { Muted(n, Modifier.testTag("list.notice")) } }
    songs.error?.let { e ->
        item(key = "list.error") {
            Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("list.error"))
        }
    }
    state.loadingText?.let { t -> item(key = "list.loading") { Muted(t, Modifier.testTag("list.loading")) } }
    state.failure?.let { f ->
        item(key = "list.failure") {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("list.failure"), verticalAlignment = Alignment.CenterVertically) {
                Text(f, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
                TextButton(onClick = actions::retry, modifier = Modifier.testTag("list.retry")) { Text(L.TRY_AGAIN) }
            }
        }
    }
    if (state.load != ListLoad.READY) return
    if (state.isEmpty) {
        item(key = "list.empty") { Muted(state.emptyText, Modifier.testTag("list.empty")) }
        return
    }
    if (state.shows.isNotEmpty()) {
        items(state.shows, key = { "show:" + it.name }) { show ->
            Column(
                Modifier.fillMaxWidth().clickable { actions.navigate(show.route) }.padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag("list.show." + show.name),
            ) {
                Text(show.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(show.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    if (wide) item(key = "list.head") { HeadingRow(state, actions, columns) }
    for ((i, section) in state.sections.withIndex()) {
        section.heading?.let { h ->
            item(key = "season:$i") {
                Text(
                    h,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).testTag("list.season.$h"),
                )
            }
        }
        items(section.rows, key = { "row:" + it.key }) { row ->
            val badge = rowBadge(row, actions)
            SongRowBox(row, actions, songs, wide, reorder, actions::dragKeys) { gestures, titleModifier, onMore ->
                if (wide) {
                    WideRow(row, cover, gestures, titleModifier, songs, onMore, actions.songs != null, badge, columns)
                } else {
                    NarrowRow(row, cover, gestures, songs, onMore, actions.songs, badge)
                }
            }
        }
    }
    if (state.canLoadMore) {
        item(key = "list.more") {
            // Shown at the end of the list: it loads the next page by itself once, and is the button to try again.
            LaunchedEffect(state.rows.size) { if (state.moreError == null) actions.loadMore() }
            Column(Modifier.padding(16.dp)) {
                state.moreError?.let { e -> Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (state.loadingMore) {
                    Muted(L.LOADING)
                } else {
                    OutlinedButton(onClick = actions::loadMore, modifier = Modifier.testTag("list.more")) { Text(L.LOAD_MORE) }
                }
            }
        }
    }
}

/**
 * The title (with [showTitle]), the summary, a playlist's cover, the "← Shows" link, and the song actions:
 * Add All (an own playlist with songs) and, on the narrow layout, Select.
 */
@Composable
fun ListHeader(
    state: LibraryListState,
    actions: LibraryListActions,
    cover: CoverImage,
    wide: Boolean,
    showTitle: Boolean,
    songs: SongInteractionState = SongInteractionState(),
    /** The cover above the title instead of beside it (a narrow middle on the wide layout). */
    stacked: Boolean = false,
) {
    val coverBox: @Composable () -> Unit = {
        if (state.playlistHeader) {
            Box(Modifier.testTag("list.cover")) { cover(state.coverUrl, if (wide) 144.dp else 80.dp, CoverKind.MUSIC) }
        }
    }
    if (stacked) {
        Column(Modifier.fillMaxWidth().padding(end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            coverBox()
            ListHeaderText(state, actions, wide, showTitle, songs)
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(start = if (wide) 0.dp else 16.dp, end = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        coverBox()
        ListHeaderText(state, actions, wide, showTitle, songs, Modifier.weight(1f))
    }
}

/** The header's title, summary and actions. */
@Composable
private fun ListHeaderText(state: LibraryListState, actions: LibraryListActions, wide: Boolean, showTitle: Boolean,
    songs: SongInteractionState, modifier: Modifier = Modifier) {
    Column(modifier) {
        if (state.backToShows) {
            TextButton(onClick = { actions.navigate(Route.Shows) }, modifier = Modifier.testTag("list.backToShows")) { Text(L.BACK_TO_SHOWS) }
        }
        if (showTitle) {
            Text(
                state.title,
                style = if (state.playlistHeader) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("middle.title"),
            )
        }
        if (state.summary.isNotEmpty()) {
            Text(
                state.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("list.summary"),
            )
        }
        val picker = LocalFilePicker.current
        val onUpload: (() -> Unit)? = if (state.upload != null && picker != null) ({ picker.pick { actions.uploadFiles(it) } }) else null
        actions.songs?.let { s -> SongHeaderActions(state, songs, s, wide, onAddLink = actions::addFromLink, onUpload = onUpload) }
        actions.availableOffline?.collectAsState()?.value?.let { OfflineSwitch(it, actions) }
    }
}

// ---- Wide: the table ----

private val NUM_WIDTH = 40.dp
private val COVER = 40.dp
private val ADDED_WIDTH = 120.dp
private val TIME_WIDTH = 64.dp
private val MORE_WIDTH = 48.dp
private val BADGE_WIDTH = 136.dp
private val ROW_PADDING = 8.dp
private val LIST_PADDING = 24.dp

/** The narrowest the title / artist column gets before an optional column goes ([wideColumns]). */
internal val TITLE_MIN_WIDTH = 160.dp
private val ALBUM_MIN_WIDTH = 100.dp
private val BARE_TITLE_MIN_WIDTH = 120.dp
private val STACKED_HEADER_BELOW = 360.dp

/**
 * Which of the wide table's optional columns show. The web's table squeezes its columns and the narrow layout
 * hides album, date added and time, never the title; here a fixed-width column can't squeeze, so the optional
 * ones go one by one as the middle narrows (desktop windows of about 960 px with the sidebar and the panel,
 * tablets in portrait): first the offline badges' column (the badge moves beside the title), then date added,
 * then album, then time. Below that (a tablet's 800 dp in portrait leaves the middle about 220 dp, as on the
 * web) the number goes too; the cover, title / artist and ⋯ always show.
 */
data class WideColumns(val album: Boolean, val added: Boolean, val badge: Boolean, val time: Boolean, val num: Boolean = true) {
    companion object {
        val ALL = WideColumns(album = true, added = true, badge = true, time = true)
    }
}

/** The columns for a table [width] wide (the row's whole width); [more]: the rows have the ⋯ button. */
fun wideColumns(width: Dp, more: Boolean): WideColumns {
    val choices = listOf(
        WideColumns.ALL,
        WideColumns(album = true, added = true, badge = false, time = true),
        WideColumns(album = true, added = false, badge = false, time = true),
        WideColumns(album = false, added = false, badge = false, time = true),
    )
    val base = ROW_PADDING * 2 + NUM_WIDTH + COVER + 12.dp + (if (more) MORE_WIDTH else 0.dp)
    for (c in choices) {
        var flexible = width - base
        if (c.added) flexible -= ADDED_WIDTH
        if (c.badge) flexible -= BADGE_WIDTH
        if (c.time) flexible -= TIME_WIDTH
        // Title and album share what's left 3 : 2.
        val fits = if (c.album) flexible * 0.6f >= TITLE_MIN_WIDTH && flexible * 0.4f >= ALBUM_MIN_WIDTH else flexible >= TITLE_MIN_WIDTH
        if (fits) return c
    }
    val bare = WideColumns(album = false, added = false, badge = false, time = false)
    // The number goes last, while the title would be narrower than [BARE_TITLE_MIN_WIDTH] with it.
    return if (width - base >= BARE_TITLE_MIN_WIDTH) bare else bare.copy(num = false)
}

/** The list's padding around the table: less where the middle is narrow (a tablet in portrait). */
internal fun listPadding(middle: Dp): Dp = if (middle < 480.dp) 12.dp else LIST_PADDING

@Composable
private fun HeadingRow(state: LibraryListState, actions: LibraryListActions, columns: WideColumns) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = ROW_PADDING, vertical = 4.dp).testTag("list.headings"),
            verticalAlignment = Alignment.CenterVertically) {
            if (columns.num) Heading(state, actions, SortColumn.NUM, Modifier.width(NUM_WIDTH))
            Spacer(Modifier.width(COVER + 12.dp))
            Row(Modifier.weight(3f), verticalAlignment = Alignment.CenterVertically) {
                Heading(state, actions, SortColumn.TITLE, Modifier.weight(1f, fill = false))
                Text(" · ", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                Heading(state, actions, SortColumn.ARTIST, Modifier.weight(1f, fill = false))
            }
            if (columns.album) Heading(state, actions, SortColumn.ALBUM, Modifier.weight(2f))
            if (columns.added) Heading(state, actions, SortColumn.ADDED, Modifier.width(ADDED_WIDTH))
            if (columns.badge) Spacer(Modifier.width(BADGE_WIDTH))
            if (columns.time) Heading(state, actions, SortColumn.DURATION, Modifier.width(TIME_WIDTH), end = true)
            if (actions.songs != null) Spacer(Modifier.width(MORE_WIDTH))
        }
        HorizontalDivider()
    }
}

/** A column heading: a button that sorts by it (with the arrow when sorted), or its label where the list doesn't sort. */
@Composable
private fun Heading(state: LibraryListState, actions: LibraryListActions, column: SortColumn, modifier: Modifier = Modifier, end: Boolean = false) {
    val arrow = state.sort.arrow(column)
    val text = column.label + if (arrow.isEmpty() || !state.sortable(column)) "" else " $arrow"
    val style = MaterialTheme.typography.labelLarge
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val align = if (end) TextAlign.End else TextAlign.Start
    if (!state.sortable(column)) {
        Text(column.label, style = style, color = color, textAlign = align, modifier = modifier)
        return
    }
    Text(
        text,
        style = style,
        color = if (arrow.isEmpty()) color else MaterialTheme.colorScheme.primary,
        textAlign = align,
        maxLines = 1,
        modifier = modifier.clickable { actions.sortBy(column) }.padding(vertical = 6.dp)
            .semantics { contentDescription = L.SORT_BY + column.label }.testTag("list.sort." + column.key),
    )
}

@Composable
private fun WideRow(row: LibraryRow, cover: CoverImage, gestures: Modifier, titleModifier: Modifier, songs: SongInteractionState,
    onMore: () -> Unit, more: Boolean, badge: OfflineBadge?, columns: WideColumns) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).selectedBackground(row.key in songs.selected, MaterialTheme.colorScheme.secondaryContainer).then(gestures)
            .greyedOut(row).padding(horizontal = ROW_PADDING, vertical = 6.dp).testTag("list.row." + row.key),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (columns.num) {
            Text(row.num.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(NUM_WIDTH))
        }
        cover(row.coverUrl, COVER, row.coverKind)
        Spacer(Modifier.width(12.dp))
        TitleArtist(row, Modifier.weight(3f).then(titleModifier))
        // Without its column the badge sits beside the title (as on the narrow rows).
        if (!columns.badge) badge?.let { OfflineBadgeView(it, row.key) }
        if (columns.album) {
            Text(row.album, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(2f).padding(end = 8.dp))
        }
        if (columns.added) {
            Text(row.added, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                modifier = Modifier.width(ADDED_WIDTH))
        }
        if (columns.badge) Box(Modifier.width(BADGE_WIDTH), contentAlignment = Alignment.CenterEnd) { badge?.let { OfflineBadgeView(it, row.key) } }
        if (columns.time) {
            Text(row.time, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(TIME_WIDTH))
        }
        if (more) SongMoreButton(row, onMore)
    }
}

// ---- Narrow: number (or the Select mode's checkbox), cover, title and artist ----

@Composable
private fun NarrowRow(row: LibraryRow, cover: CoverImage, gestures: Modifier, songs: SongInteractionState, onMore: () -> Unit,
    interactions: SongInteractions?, badge: OfflineBadge?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).selectedBackground(row.key in songs.selected, MaterialTheme.colorScheme.secondaryContainer).then(gestures)
            .greyedOut(row).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp).testTag("list.row." + row.key),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (songs.selecting && interactions != null) {
            SelectBox(row, row.key in songs.selected) { interactions.toggleSelected(row.key) }
        } else {
            Text(row.num.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End, modifier = Modifier.width(28.dp))
        }
        Spacer(Modifier.width(12.dp))
        cover(row.coverUrl, COVER, row.coverKind)
        Spacer(Modifier.width(12.dp))
        TitleArtist(row, Modifier.weight(1f))
        badge?.let { OfflineBadgeView(it, row.key) }
        if (!songs.selecting && interactions != null) SongMoreButton(row, onMore)
    }
}

@Composable
private fun TitleArtist(row: LibraryRow, modifier: Modifier) {
    Column(modifier.padding(end = 8.dp).testTag("list.title." + row.key)) {
        Text(row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = songTitleColor(row.itemId), modifier = Modifier.testTag("list.titleText." + row.key))
        if (row.subtitle.isNotEmpty()) {
            Text(row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

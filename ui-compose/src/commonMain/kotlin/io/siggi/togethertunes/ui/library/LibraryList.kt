package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.LibraryListState
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel.Companion as L
import io.siggi.togethertunes.shared.viewmodel.LibraryRow
import io.siggi.togethertunes.shared.viewmodel.ListLoad
import io.siggi.togethertunes.shared.viewmodel.SortColumn
import io.siggi.togethertunes.ui.frame.CoverImage

// The library lists in the middle (the web's `libview.ts`; ui.md "Layout (desktop)" and "Mobile"): the header
// (title, summary, the playlist's cover), "Loading…", the failure with Try again, the empty text, the rows and
// Load more. Wide: a table with #, cover, title / artist, album, date added and time, with sortable headings
// (not for a show's episodes). Narrow: number, cover, title and artist (the web hides the headings there).
// The Shows overview lists the shows; one show has its seasons as headings. What it shows is the shared
// LibraryListViewModel's; the song interactions and menus come with the next A5 step (a click opens the item).

/** What the list's controls do ([LibraryListViewModel] and the frame's navigation in the app). */
interface LibraryListActions {
    fun navigate(route: Route)
    fun sortBy(column: SortColumn)
    fun loadMore()
    fun retry()
}

/** [vm]'s actions, with [navigate] the frame's. */
fun libraryListActions(vm: LibraryListViewModel, navigate: (Route) -> Unit): LibraryListActions = object : LibraryListActions {
    override fun navigate(route: Route) = navigate(route)
    override fun sortBy(column: SortColumn) = vm.sortBy(column)
    override fun loadMore() = vm.loadMore()
    override fun retry() = vm.retry()
}

/** The wide layout's list for [vm]: its own scrolling column, the header first. */
@Composable
fun LibraryListScreen(vm: LibraryListViewModel, navigate: (Route) -> Unit, cover: CoverImage, modifier: Modifier = Modifier) {
    val state by vm.state.collectAsState()
    val actions = libraryListActions(vm, navigate)
    LazyColumn(modifier.fillMaxSize().testTag("list.screen"), contentPadding = PaddingValues(24.dp)) {
        item(key = "list.header") { ListHeader(state, actions, cover, wide = true, showTitle = true) }
        libraryListItems(state, actions, cover, wide = true)
    }
}

/**
 * The list's rows and states in a lazy list (the narrow layout puts them under its own large title, so the
 * header here shows the title only with [showTitle]).
 */
fun LazyListScope.libraryListItems(state: LibraryListState, actions: LibraryListActions, cover: CoverImage, wide: Boolean) {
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
    if (wide) item(key = "list.head") { HeadingRow(state, actions) }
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
            if (wide) WideRow(row, actions, cover) else NarrowRow(row, actions, cover)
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

/** The title (with [showTitle]), the summary, a playlist's cover and the "← Shows" link. */
@Composable
fun ListHeader(state: LibraryListState, actions: LibraryListActions, cover: CoverImage, wide: Boolean, showTitle: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = if (wide) 0.dp else 16.dp, end = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (state.playlistHeader) {
            Box(Modifier.testTag("list.cover")) { cover(state.coverUrl, if (wide) 144.dp else 80.dp) }
        }
        Column(Modifier.weight(1f)) {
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
        }
    }
}

// ---- Wide: the table ----

private val NUM_WIDTH = 40.dp
private val COVER = 40.dp
private val ADDED_WIDTH = 120.dp
private val TIME_WIDTH = 64.dp

@Composable
private fun HeadingRow(state: LibraryListState, actions: LibraryListActions) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Heading(state, actions, SortColumn.NUM, Modifier.width(NUM_WIDTH))
            Spacer(Modifier.width(COVER + 12.dp))
            Row(Modifier.weight(3f), verticalAlignment = Alignment.CenterVertically) {
                Heading(state, actions, SortColumn.TITLE)
                Text(" · ", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Heading(state, actions, SortColumn.ARTIST)
            }
            Heading(state, actions, SortColumn.ALBUM, Modifier.weight(2f))
            Heading(state, actions, SortColumn.ADDED, Modifier.width(ADDED_WIDTH))
            Heading(state, actions, SortColumn.DURATION, Modifier.width(TIME_WIDTH), end = true)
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
private fun WideRow(row: LibraryRow, actions: LibraryListActions, cover: CoverImage) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { actions.navigate(row.route) }.padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("list.row." + row.key),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(row.num.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(NUM_WIDTH))
        cover(row.coverUrl, COVER)
        Spacer(Modifier.width(12.dp))
        TitleArtist(row, Modifier.weight(3f))
        Text(row.album, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(2f).padding(end = 8.dp))
        Text(row.added, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            modifier = Modifier.width(ADDED_WIDTH))
        Text(row.time, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(TIME_WIDTH))
    }
}

// ---- Narrow: number, cover, title and artist ----

@Composable
private fun NarrowRow(row: LibraryRow, actions: LibraryListActions, cover: CoverImage) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { actions.navigate(row.route) }.padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("list.row." + row.key),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(row.num.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End, modifier = Modifier.width(28.dp))
        Spacer(Modifier.width(12.dp))
        cover(row.coverUrl, COVER)
        Spacer(Modifier.width(12.dp))
        TitleArtist(row, Modifier.weight(1f))
    }
}

@Composable
private fun TitleArtist(row: LibraryRow, modifier: Modifier) {
    Column(modifier.padding(end = 8.dp)) {
        Text(row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = listOfNotNull(row.artist.takeIf { it.isNotEmpty() }, row.status).joinToString(" · ")
        if (sub.isNotEmpty()) {
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

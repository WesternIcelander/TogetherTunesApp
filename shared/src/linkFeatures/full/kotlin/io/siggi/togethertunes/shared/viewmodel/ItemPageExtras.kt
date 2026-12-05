package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.ItemStatus

import io.siggi.togethertunes.shared.library.sourcePageUrl

// The item page's link feature parts (PLAN.md A12, "Store builds with no trace of the link features"): the source row
// and Open in browser, Fetch again and add to my library, Find a music video…. The store build's copy
// (src/linkFeatures/store/) declares the same names without them.

/** The page's action buttons. */
enum class ItemAction(private val text: String) {
    ADD_TO_LIBRARY("Add to my library"),
    FETCH_AND_ADD(""),
    REMOVE_FROM_LIBRARY("Remove from my library"),
    COPY_LINK("Copy link"),

    /** The system's share sheet with the page's link (where the platform has one; the app's addition). */
    SHARE("Share…"),
    RETRY("Retry"),
    PIN("Pin"),
    UNPIN("Unpin"),
    PURGE("Purge media"),

    /** Undo the last media change (labelled with its time: [ItemPageState.undoLabel]). */
    UNDO("Undo"),

    /** Find a music video… (no linked video yet; may import links). */
    FIND_VIDEO(""),

    /** Delete record (admins). */
    DELETE_RECORD("Delete record"),
    ;

    /** The button's label (the link features' from [LinkTexts]). */
    val label: String
        get() = when (this) {
            FETCH_AND_ADD -> LinkTexts.FETCH_AND_ADD
            FIND_VIDEO -> LinkTexts.FIND_A_MUSIC_VIDEO
            else -> text
        }
}

/** What the item page shows of the link features. */
data class ItemPageExtras(
    /** The source's page ("Open in browser"), for an item fetched from a link. */
    val sourceUrl: String? = null,
)

const val OPEN_IN_BROWSER = LinkTexts.OPEN_IN_BROWSER
const val SOURCE_UPLOAD = "Upload"
const val SOURCE_LINK = LinkTexts.FROM_A_LINK

/** A purged item the server can fetch again. */
internal const val EXPIRED_RESTORABLE = LinkTexts.EXPIRED_FETCHED

/** The page's [ItemPageExtras] for [i]. */
internal fun itemPageExtras(i: ItemDetails): ItemPageExtras = ItemPageExtras(sourceUrl = sourcePageUrl(i.source, i.youtubeId))

/** The fields after Kind: where the item came from. */
internal fun extraItemFields(i: ItemDetails): List<ItemField> =
    listOf(ItemField("Source", if (i.source == ItemSource.UPLOAD) SOURCE_UPLOAD else SOURCE_LINK))

/** Add to my library (or Fetch again and add, for an expired item fetched from a link), or null: neither. */
internal fun libraryAddAction(i: ItemDetails): ItemAction? = when {
    i.status == ItemStatus.FAILED && !i.restorable() -> null
    i.status == ItemStatus.PURGED && i.restorable() -> ItemAction.FETCH_AND_ADD
    else -> ItemAction.ADD_TO_LIBRARY
}

/** Find a music video… (no linked video yet; may import links). */
internal fun extraItemActions(i: ItemDetails, host: ItemHost?): List<ItemAction> =
    if (host?.hasPermission(IMPORT_LINKS_PERMISSION) == true && i.links.none { l -> l.type != LinkType.EXTERNAL && l.item != null }) {
        listOf(ItemAction.FIND_VIDEO)
    } else {
        emptyList()
    }

/** The link features' action buttons. */
internal fun ItemPageViewModel.extraAct(action: ItemAction, item: ItemDetails) {
    when (action) {
        ItemAction.FETCH_AND_ADD -> addToLibrary(item)
        ItemAction.FIND_VIDEO -> tools.findVideo()
        else -> Unit
    }
}

/** The song menu's Find a music video…: the search starts when [itemId]'s page shows next. */
fun ItemPages.findVideoNext(itemId: String) = whenShown(itemId) { page -> page.whenLoaded { page.tools.findVideo() } }

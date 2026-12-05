package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemStatus

// The store build's copy of src/linkFeatures/full/'s ItemPageExtras.kt (PLAN.md A12): the same names, for a build
// whose items are all treated alike.

/** The page's action buttons. */
enum class ItemAction(private val text: String) {
    ADD_TO_LIBRARY("Add to my library"),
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

    /** Delete record (admins). */
    DELETE_RECORD("Delete record"),
    ;

    /** The button's label. */
    val label: String get() = text
}

/** What only some builds' item pages show: nothing here. */
class ItemPageExtras {
    override fun equals(other: Any?): Boolean = other is ItemPageExtras
    override fun hashCode(): Int = 0
}

/** Never shown here ([restorable] is always false). */
internal const val EXPIRED_RESTORABLE = "Media expired."

@Suppress("UNUSED_PARAMETER")
internal fun itemPageExtras(i: ItemDetails): ItemPageExtras = ItemPageExtras()

@Suppress("UNUSED_PARAMETER")
internal fun extraItemFields(i: ItemDetails): List<ItemField> = emptyList()

/** Add to my library, except for a failed or expired item (adding it would need the server to get it again). */
internal fun libraryAddAction(i: ItemDetails): ItemAction? =
    if (i.status == ItemStatus.FAILED || i.status == ItemStatus.PURGED) null else ItemAction.ADD_TO_LIBRARY

@Suppress("UNUSED_PARAMETER")
internal fun extraItemActions(i: ItemDetails, host: ItemHost?): List<ItemAction> = emptyList()

@Suppress("UNUSED_PARAMETER")
internal fun ItemPageViewModel.extraAct(action: ItemAction, item: ItemDetails) = Unit

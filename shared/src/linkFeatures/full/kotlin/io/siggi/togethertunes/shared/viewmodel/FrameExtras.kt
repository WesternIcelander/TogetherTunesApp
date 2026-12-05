package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.ExtraApis
import io.siggi.togethertunes.shared.frame.OFFLINE_ACTION
import kotlinx.coroutines.CoroutineScope

// The frame's link feature parts (PLAN.md A12, "Store builds with no trace of the link features"): the Add from link
// dialog and who may use it. Full builds only; the store build's copy (src/linkFeatures/store/) is empty.

/** The frame's link feature parts (an interface, so tests can stand in for the frame). */
interface FrameExtras {
    /** The Add from link dialog (with its classify question), or null without [ExtraApis.linkImport]. */
    val addLink: AddFromLinkViewModel?

    /** May import links (`library.youtube`): Add from link, Search online, Find a music video…. */
    val canImportLinks: Boolean

    /** "+ Add from link" can be offered: links can be imported and the frame has the dialog. */
    val canAddFromLink: Boolean get() = addLink != null && canImportLinks

    /** Opens the Add from link dialog for [options] (refused offline). */
    fun addFromLink(options: AddLinkOptions)

    /** The frame goes. */
    fun close() = Unit
}

/** The frame's [FrameExtras]. */
internal fun frameExtras(frame: FrameViewModel, apis: ExtraApis, scope: CoroutineScope, nowMs: () -> Double): FrameExtras =
    FrameLinkFeatures(frame, apis, scope, nowMs)

private class FrameLinkFeatures(
    private val frame: FrameViewModel,
    apis: ExtraApis,
    scope: CoroutineScope,
    nowMs: () -> Double,
) : FrameExtras {
    override val addLink: AddFromLinkViewModel? = apis.linkImport?.let {
        AddFromLinkViewModel(it, scope, onAdded = { _, text, _ -> frame.addedWithNotice(text) }, nowMs = nowMs)
    }

    override val canImportLinks: Boolean get() = frame.hasPermission(IMPORT_LINKS_PERMISSION)

    override fun addFromLink(options: AddLinkOptions) {
        if (frame.editsOffline) frame.showError(OFFLINE_ACTION) else addLink?.open(options)
    }

    override fun close() {
        addLink?.cancel()
    }
}

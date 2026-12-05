package io.siggi.togethertunes.shared

import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomStateYou

// The link features' small pieces of common code (PLAN.md A12, "Store builds with no trace of the link features"):
// src/linkFeatures/store/ declares the same functions, doing nothing. Common code calls only these neutral names.

/** [this] with nothing more allowed than the read-only fork allows. */
internal fun RoomStateYou.withExtrasOff(): RoomStateYou = copy(canYoutube = false)

/** [this] with what the full build also keeps of [summary]. */
internal fun RoomItem.withExtrasFrom(summary: ItemSummary): RoomItem = copy(source = summary.source)

/** The link features' server calls for one account (each null: that feature isn't offered; tests leave them out). */
class ExtraApis(
    val linkImport: io.siggi.togethertunes.shared.library.LinkImportApi? = null,
    val onlineSearch: io.siggi.togethertunes.shared.library.OnlineSearchApi? = null,
    val videoSearch: io.siggi.togethertunes.shared.library.VideoSearchApi? = null,
    val serviceAdmin: io.siggi.togethertunes.shared.admin.ServiceAdminApi? = null,
)

/** [ExtraApis] over [session]'s API client. */
fun sessionExtraApis(session: io.siggi.togethertunes.shared.session.AccountSession): ExtraApis = ExtraApis(
    linkImport = io.siggi.togethertunes.shared.library.SessionLinkImportApi(session),
    onlineSearch = io.siggi.togethertunes.shared.library.SessionOnlineSearchApi(session),
    videoSearch = io.siggi.togethertunes.shared.library.SessionVideoSearchApi(session),
    serviceAdmin = io.siggi.togethertunes.shared.admin.SessionServiceAdminApi(session),
)

package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.admin.AdminSetting
import io.siggi.togethertunes.shared.admin.CardsInfo
import io.siggi.togethertunes.shared.admin.FontsInfo
import io.siggi.togethertunes.shared.admin.ServerAdminApi
import io.siggi.togethertunes.shared.admin.ServiceStatus
import io.siggi.togethertunes.shared.admin.SettingsResponse
import io.siggi.togethertunes.shared.upload.UploadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

// Administration's server half (*admin.settings*; the web's `admin.ts` Settings, Fonts and Card images tabs): the server
// settings with the storage box and the online video service box, the card fonts, and the custom card images. Jobs
// (*admin.jobs*) is the Encodes screen's EncodesViewModel over `/api/admin/jobs`. Every rule is the server's.

/** A part that polls while it is shown ([show] / [hide], each [show] with its [hide]) and [needsPoll] says so. */
abstract class PollingAdminPart(scope: CoroutineScope, private val pollMs: Long) : AdminPart(scope) {
    private var shows = 0
    private var poll: Job? = null

    /** Whether the part should fetch again in [pollMs] (an update or a download runs). */
    protected abstract fun needsPoll(): Boolean

    /** The fetch a poll does. */
    protected abstract suspend fun pollOnce()

    /** The section shows: polling may run. */
    fun show() {
        if (closed) return
        shows++
        pollIfNeeded()
    }

    /** The section went away: polling stops once nothing shows it. */
    fun hide() {
        shows = maxOf(0, shows - 1)
        if (shows == 0) {
            poll?.cancel()
            poll = null
        }
    }

    /** After a fetch: starts the poll when it is needed and the section shows. */
    protected fun pollIfNeeded() {
        if (closed || shows == 0 || pollMs <= 0 || poll?.isActive == true || !needsPoll()) return
        poll = scope.launch {
            while (shows > 0 && needsPoll()) {
                delay(pollMs)
                try {
                    pollOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Shown by the fetch itself where it matters; the poll goes on.
                }
            }
        }
    }

    override fun close() {
        super.close()
        poll?.cancel()
        poll = null
    }
}

// ---- Settings ----

/** One field of the settings form. */
data class SettingFieldView(
    val key: String,
    /** [AdminSetting.type]. */
    val type: String,
    val draft: SettingDraft,
    /** An enum's choices. */
    val options: List<String> = emptyList(),
    /** A secret's or an empty field's placeholder. */
    val placeholder: String? = null,
    /** "default: …", or for a secret "set" / "not set". */
    val defaultLine: String,
    /** Default (or Clear for a secret) and its hint. */
    val resetLabel: String,
    val resetHint: String,
    val resetting: Boolean = false,
)

/** A heading and its fields (consecutive settings of one group, in the server's order, as the web shows them). */
data class SettingGroupView(val label: String, val fields: List<SettingFieldView>)

/** The online video service box. */
data class ServiceBoxState(
    val status: String = FrameViewModel.LOADING,
    val versions: List<String> = emptyList(),
    val provider: String? = null,
    val lastUpdate: String? = null,
    val lastUpdateWarning: Boolean = false,
    val canUpdate: Boolean = false,
    val canShowLog: Boolean = false,
    val busy: Boolean = false,
    /** What Update now or Test connection said, and whether it is good. */
    val result: String? = null,
    val resultOk: Boolean = true,
    val log: String? = null,
    val error: String? = null,
)

/** What the Settings section shows. */
data class AdminSettingsState(
    val loaded: Boolean = false,
    /** A failed load (with the 401 / 403 texts). */
    val error: String? = null,
    /** What the last action did ("Saved …", a coupled switch's notice). */
    val notice: String? = null,
    /** Why Save or Default failed. */
    val formError: String? = null,
    val groups: List<SettingGroupView> = emptyList(),
    val storageLine: String? = null,
    val storageWarning: String? = null,
    /** The note without the tool that removes personal data from uploads, or null. */
    val cleaningNote: String? = null,
    val service: ServiceBoxState = ServiceBoxState(),
    /** The online video service box shows (never in a store build: [StoreBuild]). */
    val serviceShown: Boolean = !StoreBuild.enabled,
    val saving: Boolean = false,
    /** The output encoding question before a save or reset, or null. */
    val question: String? = null,
) {
    val questionOk: String get() = ServerAdminRules.CHANGE
}

/** Administration → Settings: the server settings form, the storage box and the online video service box. */
class AdminSettingsViewModel(
    private val api: ServerAdminApi,
    scope: CoroutineScope,
    pollMs: Long = POLL_MS,
) : PollingAdminPart(scope, pollMs) {
    private val mutableState = MutableStateFlow(AdminSettingsState())
    val state: StateFlow<AdminSettingsState> = mutableState.asStateFlow()

    private var settings: List<AdminSetting> = emptyList()
    private val drafts = mutableMapOf<String, SettingDraft>()
    private var resetting: String? = null
    private var service: ServiceStatus? = null

    /** What the open question goes on with. */
    private var pending: (suspend () -> Unit)? = null

    private fun update(f: (AdminSettingsState) -> AdminSettingsState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    /** Loads the settings, then the storage and the service boxes. */
    fun load() = launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) {
        val r = api.settings()
        if (closed) return@launchGuarded
        applySettings(r, resetAll = true)
        update { it.copy(loaded = true, error = null) }
        loadStorage()
        if (!StoreBuild.enabled) loadService()
    }

    private fun applySettings(r: SettingsResponse, resetAll: Boolean, keys: Collection<String> = emptyList()) {
        settings = ServerAdminRules.withoutFonts(r.items).filter { ServerAdminRules.shown(it.key) }
        if (resetAll) drafts.clear()
        for (k in keys) drafts.remove(k)
        for (s in settings) if (s.key !in drafts) drafts[s.key] = ServerAdminRules.draftOf(s)
        drafts.keys.retainAll(settings.map { it.key }.toSet())
        r.purchaseDataRemoval?.let { p -> update { it.copy(cleaningNote = if (p) null else ServerAdminRules.CLEANING_NOTE) } }
        redraw()
    }

    private fun redraw() = update { it.copy(groups = groups()) }

    private fun groups(): List<SettingGroupView> {
        val out = mutableListOf<SettingGroupView>()
        var group: String? = null
        var fields = mutableListOf<SettingFieldView>()
        for (s in settings) {
            if (s.group != group) {
                if (group != null) out += SettingGroupView(ServerAdminRules.groupLabel(group), fields)
                group = s.group
                fields = mutableListOf()
            }
            fields += SettingFieldView(
                key = s.key,
                type = s.type,
                draft = drafts[s.key] ?: ServerAdminRules.draftOf(s),
                options = s.options.orEmpty(),
                placeholder = when (s.type) {
                    "secret" -> ServerAdminRules.secretPlaceholder(s)
                    "integer" -> ServerAdminRules.unsetPlaceholder(s.key)
                    "text" -> ServerAdminRules.TEXT_PLACEHOLDER
                    "stringList" -> ServerAdminRules.LIST_PLACEHOLDER
                    else -> null
                },
                defaultLine = ServerAdminRules.defaultLine(s),
                resetLabel = ServerAdminRules.resetLabel(s),
                resetHint = ServerAdminRules.resetHint(s),
                resetting = resetting == s.key,
            )
        }
        if (group != null) out += SettingGroupView(ServerAdminRules.groupLabel(group), fields)
        return out
    }

    private suspend fun loadStorage() {
        try {
            val s = api.storage()
            update { it.copy(storageLine = ServerAdminRules.storageLine(s), storageWarning = ServerAdminRules.storageWarning(s)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            update { it.copy(storageLine = ServerAdminRules.STORAGE + ": " + message(e), storageWarning = null) }
        }
    }

    // ---- The form ----

    /** A text, number, list, enum or secret field changed. */
    fun setText(key: String, text: String) = edit(key) { it.copy(text = text) }

    /** An upload quota's parts changed. */
    fun setQuota(key: String, perHour: String, maxItemBytes: String) = edit(key) { it.copy(perHour = perHour, maxItemBytes = maxItemBytes) }

    /**
     * A switch changed. Uploads need library requests: turning guest uploads on turns guest library requests on too, and
     * turning those off turns uploads off, with a notice (the server does the same and says so).
     */
    fun setChecked(key: String, checked: Boolean) {
        edit(key) { it.copy(checked = checked) }
        val switches = settings.filter { it.type == "boolean" }.map { it.key }.toSet()
        val change = RoomSettingsRules.coupledChange(key, checked, { k -> if (k in switches) drafts[k]?.checked else null }) { it } ?: return
        if (change.key !in switches) return
        edit(change.key) { it.copy(checked = change.value) }
        update { it.copy(notice = change.notice) }
    }

    private fun edit(key: String, f: (SettingDraft) -> SettingDraft) {
        if (closed) return
        val s = settings.firstOrNull { it.key == key } ?: return
        drafts[key] = f(drafts[key] ?: ServerAdminRules.draftOf(s))
        redraw()
    }

    /** Save settings: what changed, asked first when it changes the output encoding. */
    fun save() {
        if (closed || mutableState.value.saving || pending != null) return
        val c = ServerAdminRules.changes(settings, drafts)
        if (c.error != null) {
            update { it.copy(formError = c.error, notice = null) }
            return
        }
        if (c.changes.isEmpty()) {
            update { it.copy(notice = ServerAdminRules.NOTHING_CHANGED, formError = null) }
            return
        }
        update { it.copy(saving = true, formError = null, notice = null) }
        askThen(c.changes, done = { update { it.copy(saving = false) } }) {
            val r = api.patchSettings(c.changes)
            applySettings(r, resetAll = false, keys = c.changes.keys)
            update { it.copy(notice = ServerAdminRules.savedText(c.changes.keys, r.adjusted, ::switchAfter)) }
            loadStorage()
        }
    }

    /** Default (or Clear for a secret): the setting goes back to its default; asked first when it changes the output encoding. */
    fun reset(key: String) {
        if (closed || resetting != null || pending != null) return
        val s = settings.firstOrNull { it.key == key } ?: return
        resetting = key
        update { it.copy(formError = null, notice = null) }
        redraw()
        val asIf = JsonObject(mapOf(key to (s.default ?: JsonNull)))
        askThen(asIf, done = {
            resetting = null
            redraw()
        }) {
            val r = api.patchSettings(JsonObject(mapOf(key to JsonNull)))
            applySettings(r, resetAll = false, keys = listOf(key))
            update { it.copy(notice = ServerAdminRules.resetText(key, r.adjusted, ::switchAfter)) }
            loadStorage()
        }
    }

    /** A switch's value now (for the notice of what the server adjusted). */
    private fun switchAfter(key: String): Boolean? =
        (settings.firstOrNull { it.key == key }?.value as? JsonPrimitive)?.booleanOrNull

    /**
     * Runs [action] (its failure is the form's error), first asking about the output encoding when [changes] touch it
     * and the server says items would re-encode; [done] runs once it is through (or not wanted).
     */
    private fun askThen(changes: JsonObject, done: () -> Unit, action: suspend () -> Unit) {
        scope.launch {
            try {
                if (ServerAdminRules.touchesEncoding(changes)) {
                    val (profile, bitrate) = ServerAdminRules.encodingQuery(settings, changes)
                    val question = ServerAdminRules.encodingQuestion(api.encoding(profile, bitrate))
                    if (question != null) {
                        pending = {
                            try {
                                action()
                            } finally {
                                done()
                            }
                        }
                        update { it.copy(question = question) }
                        return@launch
                    }
                }
                action()
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(formError = message(e)) }
                done()
            }
        }
    }

    /** The answer to the encoding question: [ok] saves, else nothing changes. */
    fun answer(ok: Boolean) {
        val go = pending ?: return
        pending = null
        update { it.copy(question = null) }
        scope.launch {
            try {
                if (ok) go() else Unit
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(formError = message(e)) }
            } finally {
                if (!ok) {
                    resetting = null
                    update { it.copy(saving = false) }
                    redraw()
                }
            }
        }
    }

    // ---- The online video service box ----

    private suspend fun loadService() {
        if (StoreBuild.enabled) return
        val s = try {
            api.serviceStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            update { it.copy(service = it.service.copy(status = ServerAdminRules.SERVICE_TITLE + ": " + message(e), canUpdate = false, canShowLog = false)) }
            return
        }
        service = s
        val last = ServerAdminRules.lastUpdateText(s)
        val usable = s.configured && s.reachable
        update {
            it.copy(
                service = it.service.copy(
                    status = ServerAdminRules.serviceStatusText(s),
                    versions = ServerAdminRules.versionLines(s),
                    provider = ServerAdminRules.providerText(s),
                    lastUpdate = last?.first,
                    lastUpdateWarning = last?.second == true,
                    canUpdate = usable && !ServerAdminRules.updating(s),
                    canShowLog = usable,
                ),
            )
        }
        pollIfNeeded()
    }

    override fun needsPoll(): Boolean = service?.let(ServerAdminRules::updating) == true

    override suspend fun pollOnce() {
        if (!StoreBuild.enabled) loadService()
    }

    private fun serviceAction(block: suspend () -> Unit) {
        if (closed || mutableState.value.service.busy) return
        update { it.copy(service = it.service.copy(busy = true, error = null)) }
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(service = it.service.copy(error = message(e))) }
            } finally {
                update { it.copy(service = it.service.copy(busy = false)) }
            }
        }
    }

    /** Update now: the service fetches and tests newer tools; the box polls while it updates. Not in a store build. */
    fun updateService() {
        if (!StoreBuild.enabled) updateServiceNow()
    }

    private fun updateServiceNow() = serviceAction {
        val text = ServerAdminRules.startedText(api.updateService())
        update { it.copy(service = it.service.copy(result = text, resultOk = true)) }
        loadService()
    }

    /** Show update log. */
    fun showServiceLog() {
        if (!StoreBuild.enabled) showServiceLogNow()
    }

    private fun showServiceLogNow() = serviceAction {
        val text = ServerAdminRules.logText(api.serviceLog())
        update { it.copy(service = it.service.copy(log = text)) }
    }

    /** Test connection: the URL and token in the form (saved or not), else the stored ones. */
    fun testService() {
        if (!StoreBuild.enabled) testServiceNow()
    }

    private fun testServiceNow() = serviceAction {
        val url = drafts[ServerAdminRules.SERVICE_URL]?.text?.trim()?.ifEmpty { null }
        val token = drafts[ServerAdminRules.SERVICE_TOKEN]?.text?.trim()?.ifEmpty { null }
        update { it.copy(service = it.service.copy(result = ServerAdminRules.TESTING, resultOk = true)) }
        val t = try {
            api.testService(url, token)
        } catch (e: Exception) {
            update { it.copy(service = it.service.copy(result = null)) }
            throw e
        }
        val (text, ok) = ServerAdminRules.testText(t)
        update { it.copy(service = it.service.copy(result = text, resultOk = ok)) }
    }

    companion object {
        /** How often the service box is fetched again while it updates (the web's 3 s). */
        const val POLL_MS = 3000L
    }
}

// ---- Fonts ----

/** A script font's row. */
data class ScriptFontRow(
    val id: String,
    val name: String,
    val scripts: String,
    val size: String,
    val status: String,
    /** Download or Remove. */
    val action: String,
    val actionEnabled: Boolean,
    val busy: Boolean = false,
)

/** An uploaded font's row. */
data class FontUploadRow(val id: String, val line: String, val busy: Boolean = false)

/** A character without a font. */
data class UncoveredRow(val char: String, val codePoint: String, val script: String, val count: String, val font: String)

/** What the Fonts section shows. */
data class AdminFontsState(
    val loaded: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    /** Why an action failed. */
    val actionError: String? = null,
    val choices: List<CardFontChoice> = emptyList(),
    /** The card font picked in the menu (saved with Use this font). */
    val selectedFont: String = "",
    val autoDownload: Boolean = false,
    val cjkVariant: String = "",
    val cjkVariants: List<Pair<String, String>> = ServerAdminRules.CJK_VARIANTS,
    val uploads: List<FontUploadRow> = emptyList(),
    val downloadAllLabel: String = "",
    val downloadAllEnabled: Boolean = false,
    val fonts: List<ScriptFontRow> = emptyList(),
    val uncovered: List<UncoveredRow> = emptyList(),
    val uploading: Boolean = false,
    val busy: Boolean = false,
    /** The question before Download all, or null. */
    val question: String? = null,
) {
    val questionOk: String get() = ServerAdminRules.DOWNLOAD
}

/** Administration → Fonts: the card font, uploads, the script font downloads and the characters without a font. */
class AdminFontsViewModel(
    private val api: ServerAdminApi,
    scope: CoroutineScope,
    private val timeText: (Long) -> String = ::clockText,
    pollMs: Long = POLL_MS,
) : PollingAdminPart(scope, pollMs) {
    private val mutableState = MutableStateFlow(AdminFontsState())
    val state: StateFlow<AdminFontsState> = mutableState.asStateFlow()

    private var info: FontsInfo? = null
    private val busyIds = mutableSetOf<String>()

    private fun update(f: (AdminFontsState) -> AdminFontsState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    fun load() = launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) { fetch() }

    private suspend fun fetch() {
        val i = api.fonts()
        if (closed) return
        val before = info
        info = i
        update { s ->
            s.copy(
                loaded = true,
                error = null,
                choices = ServerAdminRules.cardFontChoices(i),
                // A choice not saved yet stays picked across refreshes.
                selectedFont = if (before == null || s.selectedFont == before.cardFont) i.cardFont else s.selectedFont,
                autoDownload = i.autoDownload,
                cjkVariant = i.cjkVariant,
                downloadAllLabel = ServerAdminRules.downloadAllLabel(i),
                downloadAllEnabled = i.missingBytes > 0,
            )
        }
        redraw()
        pollIfNeeded()
    }

    private fun redraw() {
        val i = info ?: return
        update { s ->
            s.copy(
                uploads = i.choices.uploads.map { FontUploadRow(it.id, ServerAdminRules.uploadLine(it.family, it.size), it.id in busyIds) },
                fonts = i.fonts.map { f ->
                    val installed = f.status == "installed"
                    ScriptFontRow(
                        id = f.id,
                        name = f.name,
                        scripts = f.scripts.joinToString(", "),
                        size = ServerAdminRules.formatSize(f.size),
                        status = ServerAdminRules.fontStatusText(f, timeText),
                        action = if (installed) ServerAdminRules.REMOVE else ServerAdminRules.DOWNLOAD,
                        actionEnabled = installed || !ServerAdminRules.fontPending(f),
                        busy = f.id in busyIds,
                    )
                },
                uncovered = i.uncovered.map { u ->
                    UncoveredRow(u.char, u.codePoint, u.script, u.count.toString(), u.font?.let { id -> i.fonts.firstOrNull { it.id == id }?.name ?: id } ?: ServerAdminRules.NONE_KNOWN)
                },
            )
        }
    }

    override fun needsPoll(): Boolean = info?.let(ServerAdminRules::fontsBusy) == true

    override suspend fun pollOnce() = fetch()

    /** Picks a card font in the menu (saved with [useCardFont]). */
    fun selectCardFont(value: String) = update { it.copy(selectedFont = value) }

    /** Use this font: `cards.font` (null for the built-in one). */
    fun useCardFont() {
        val v = mutableState.value.selectedFont
        patchSetting(ServerAdminRules.CARD_FONT_KEY, ServerAdminRules.cardFontSetting(v)?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    /** Download a missing script font when a card needs it. */
    fun setAutoDownload(on: Boolean) {
        update { it.copy(autoDownload = on) }
        patchSetting(ServerAdminRules.FONTS_AUTO, JsonPrimitive(on))
    }

    /** The preferred CJK variant. */
    fun setCjkVariant(value: String) {
        update { it.copy(cjkVariant = value) }
        patchSetting(ServerAdminRules.FONTS_CJK, JsonPrimitive(value))
    }

    private fun patchSetting(key: String, value: kotlinx.serialization.json.JsonElement) = action {
        api.patchSettings(JsonObject(mapOf(key to value)))
        update { it.copy(notice = ServerAdminRules.savedSettingText(key)) }
    }

    /** Download all, asked first. */
    fun askDownloadAll() {
        val i = info ?: return
        if (i.missingBytes == 0L) return
        update { it.copy(question = ServerAdminRules.downloadAllText(i)) }
    }

    fun answerDownloadAll(ok: Boolean) {
        update { it.copy(question = null) }
        if (ok) action { api.downloadAllFonts() }
    }

    /** A script font's Download or Remove. */
    fun fontAction(id: String) {
        val f = info?.fonts?.firstOrNull { it.id == id } ?: return
        if (f.status != "installed" && ServerAdminRules.fontPending(f)) return
        action(id) { if (f.status == "installed") api.removeFont(id) else api.downloadFont(id) }
    }

    /** Upload a font: the picked TrueType or OpenType file. */
    fun uploadFont(source: UploadSource) {
        ServerAdminRules.checkFont(source.name, source.size)?.let { e ->
            source.close()
            update { it.copy(actionError = e, notice = null) }
            return
        }
        if (mutableState.value.uploading) {
            source.close()
            return
        }
        update { it.copy(uploading = true) }
        action(done = {
            source.close()
            update { it.copy(uploading = false) }
        }) {
            val bytes = source.read(0, source.size)
            val u = api.uploadFont(bytes, ServerAdminRules.fontType(source.name, source.type))
            update { it.copy(notice = ServerAdminRules.uploadedFontText(u.family)) }
        }
    }

    /** Delete an uploaded font (the server refuses while it is the card font). */
    fun deleteUpload(id: String) {
        val u = info?.choices?.uploads?.firstOrNull { it.id == id } ?: return
        action(id) {
            api.deleteFontUpload(id)
            update { it.copy(notice = ServerAdminRules.deletedFontText(u.family)) }
        }
    }

    /** Runs [block] (busy on [id]), then fetches again; a failure is the section's action error. */
    private fun action(id: String? = null, done: () -> Unit = {}, block: suspend () -> Unit) {
        if (closed || (id != null && id in busyIds)) {
            done()
            return
        }
        if (id != null) busyIds += id
        update { it.copy(actionError = null, notice = null, busy = true) }
        redraw()
        scope.launch {
            try {
                block()
                fetch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(actionError = message(e)) }
            } finally {
                if (id != null) busyIds -= id
                update { it.copy(busy = false) }
                redraw()
                done()
            }
        }
    }

    companion object {
        /** How often the fonts are fetched again while one downloads (the web's 3 s). */
        const val POLL_MS = 3000L
    }
}

// ---- Card images ----

/** One screen's card. */
data class CardScreenRow(
    val screen: String,
    val label: String,
    val status: String,
    /** The image (absolute; changes when the image does), or null. */
    val imageUrl: String?,
    val warnings: List<String>,
    /** Upload… or Replace…. */
    val uploadLabel: String,
    val canDelete: Boolean,
    val busy: Boolean = false,
    val error: String? = null,
)

/** What the Card images section shows. */
data class AdminCardsState(
    val intro: String = ServerAdminRules.CARDS_INTRO,
    val loaded: Boolean = false,
    val error: String? = null,
    val spec: String = "",
    val screens: List<CardScreenRow> = emptyList(),
    /** The question before Delete: the screen and its text. */
    val question: Pair<String, String>? = null,
) {
    val questionOk: String get() = AdminRules.DELETE
}

/** Administration → Card images: the server-wide image per screen (upload, replace, delete). */
class AdminCardsViewModel(private val api: ServerAdminApi, scope: CoroutineScope) : AdminPart(scope) {
    private val mutableState = MutableStateFlow(AdminCardsState())
    val state: StateFlow<AdminCardsState> = mutableState.asStateFlow()

    private var info: CardsInfo? = null
    private val busy = mutableSetOf<String>()
    private val errors = mutableMapOf<String, String>()

    private fun update(f: (AdminCardsState) -> AdminCardsState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    fun load() = launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) { fetch() }

    private suspend fun fetch() {
        val i = api.cards()
        if (closed) return
        info = i
        update { it.copy(loaded = true, error = null, spec = ServerAdminRules.specText(i.output)) }
        redraw()
    }

    private fun redraw() {
        val i = info ?: return
        update { s ->
            s.copy(
                screens = i.screens.map { c ->
                    CardScreenRow(
                        screen = c.screen,
                        label = c.label,
                        status = ServerAdminRules.screenStatus(c),
                        imageUrl = c.image?.let { img -> imageUrl(img.url, img.uploadedAt) },
                        warnings = c.warnings.map { it.message },
                        uploadLabel = if (c.image != null) ServerAdminRules.REPLACE else ServerAdminRules.UPLOAD,
                        canDelete = c.image != null,
                        busy = c.screen in busy,
                        error = errors[c.screen],
                    )
                },
            )
        }
    }

    private fun imageUrl(url: String, uploadedAt: Long): String? {
        if (url.isEmpty()) return null
        val abs = if (url.startsWith("http://") || url.startsWith("https://")) url else api.absoluteUrl(url)
        return abs + (if ('?' in abs) "&" else "?") + "v=" + uploadedAt // not-ui
    }

    /** Upload… / Replace… on [screen] with the picked image (checked first; the server checks again). */
    fun upload(screen: String, source: UploadSource) {
        ServerAdminRules.checkCardFile(source.name, source.size, source.type)?.let { e ->
            source.close()
            errors[screen] = e
            redraw()
            return
        }
        cardAction(screen, done = { source.close() }) {
            val bytes = source.read(0, source.size)
            api.putCard(screen, bytes, ServerAdminRules.cardType(source.name, source.type))
        }
    }

    /** Delete on [screen], asked first. */
    fun askDelete(screen: String) {
        val c = info?.screens?.firstOrNull { it.screen == screen && it.image != null } ?: return
        update { it.copy(question = screen to ServerAdminRules.deleteCardText(c.label)) }
    }

    fun answerDelete(ok: Boolean) {
        val q = mutableState.value.question ?: return
        update { it.copy(question = null) }
        if (ok) cardAction(q.first) { api.deleteCard(q.first) }
    }

    private fun cardAction(screen: String, done: () -> Unit = {}, block: suspend () -> Unit) {
        if (closed || screen in busy) {
            done()
            return
        }
        busy += screen
        errors.remove(screen)
        redraw()
        scope.launch {
            try {
                block()
                fetch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors[screen] = message(e)
            } finally {
                busy -= screen
                redraw()
                done()
            }
        }
    }
}

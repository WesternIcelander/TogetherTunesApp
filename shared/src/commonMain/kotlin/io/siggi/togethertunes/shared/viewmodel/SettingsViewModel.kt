package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.auth.TokenStorageKind
import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.LogoPref
import io.siggi.togethertunes.shared.colour.ThemePref
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.settings.Invite
import io.siggi.togethertunes.shared.settings.SessionInfo
import io.siggi.togethertunes.shared.settings.SettingsApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

// The user settings (the web's `account.ts`; ui.md): Preferences, Account, Sessions and Invites, for the Compose and
// the SwiftUI screens. Every change goes to the server, which checks it again; the screens show its messages.

/** The settings' tabs (the web's `/account/#…`). */
enum class SettingsTab(val label: String, val section: String) {
    PREFERENCES("Preferences", "preferences"), // not-ui (section)
    ACCOUNT("Account", "account"), // not-ui (section)
    SESSIONS("Sessions", "sessions"), // not-ui (section)
    INVITES("Invites", Route.INVITES),

    /** This device's offline storage (the app's own; PLAN.md A10): only where the frame has [SettingsViewModel.storage]. */
    STORAGE(StorageRules.TAB, "storage"), // not-ui (section)

    /** The app's and the server's versions (the app's own; PLAN.md A11). */
    ABOUT(AboutRules.TAB, "about"), // not-ui (section)
}

/** Settings → Preferences. */
data class PrefsPane(
    /** The preferences came from the server (the controls work). */
    val loaded: Boolean = false,
    val prefs: UserPrefs = UserPrefs.DEFAULT,
    val colours: List<ColourFieldState> = emptyList(),
    /** "Saving…" / "Saved." */
    val status: String? = null,
    val error: String? = null,
    val diagnosticsStatus: String? = null,
    val diagnosticsError: String? = null,
    val sendingDiagnostics: Boolean = false,
    /**
     * Settings → This device (play on several devices): shows where the frame knows this install's device id; the
     * field's text and its placeholder, "Saving…" / "Saved." and the server's refusal.
     */
    val device: DevicePane? = null,
) {
    val doubleClickOptions: List<PrefOption> get() = SettingsRules.DOUBLE_CLICK_OPTIONS
    val themeOptions: List<PrefOption> get() = SettingsRules.THEME_OPTIONS
    val logoOptions: List<PrefOption> get() = SettingsRules.LOGO_OPTIONS
    val theme: String get() = prefs.theme.wire
    val logo: String get() = prefs.appearance.logo.wire
}

/** Settings → Preferences → This device: how this device is called in the devices list (`PUT /api/me/devices/{id}`). */
data class DevicePane(
    /** The name the devices list has now ("" before a room told it, or the default); the field starts with it. */
    val name: String = "",
    val status: String? = null,
    val error: String? = null,
    val busy: Boolean = false,
) {
    val heading: String get() = SettingsRules.THIS_DEVICE
    val label: String get() = SettingsRules.DEVICE_NAME
    val hint: String get() = SettingsRules.DEVICE_HINT
    val save: String get() = SettingsRules.SAVE
}

/** A linked login. */
data class IdentityRow(val id: String, val provider: String, val email: String, val linked: String, val lastLogin: String)

/** A provider that can still be linked; [url] opens in the browser. */
data class ProviderLinkRow(val label: String, val url: String)

/** Settings → Account. */
data class AccountPane(
    val userId: String = "",
    val username: String = "",
    val roles: String = "",
    val displayName: String = "",
    /** The name shown (its letter shows without a picture). */
    val name: String = "",
    /** The profile picture's absolute URL; null: the letter. */
    val avatarUrl: String? = null,
    val nameStatus: String? = null,
    val nameError: String? = null,
    val nameBusy: Boolean = false,
    val pictureStatus: String? = null,
    val pictureError: String? = null,
    val pictureBusy: Boolean = false,
    /** Why the crop dialog's Save failed (it stays open). */
    val cropError: String? = null,
    val passwordStatus: String? = null,
    val hasPassword: Boolean = true,
    val identities: List<IdentityRow> = emptyList(),
    val identitiesLoaded: Boolean = false,
    val identityError: String? = null,
    val linkable: List<ProviderLinkRow> = emptyList(),
    /** The line saying the sign-in is kept in an encrypted file ([SettingsRules.TOKEN_FILE_NOTICE]), or null (the system's store). */
    val tokenNotice: String? = null,
) {
    val letter: String get() = avatarLetter(name)
    val colour: Int get() = avatarColourIndex(userId)
}

/** A session row. */
data class SessionRow(
    val id: String,
    val device: String,
    val kind: String,
    val loggedIn: String,
    val lastSeen: String,
    val expires: String,
    /** This device's own session: marked, and its button logs out. */
    val current: Boolean,
    val busy: Boolean = false,
) {
    val button: String get() = if (current) SettingsRules.LOG_OUT else SettingsRules.REVOKE
}

/** Settings → Sessions. */
data class SessionsPane(
    val rows: List<SessionRow> = emptyList(),
    val loaded: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
    val busy: Boolean = false,
)

/** An invite row. */
data class InviteRow(val id: String, val note: String, val status: String, val created: String, val expires: String, val canRevoke: Boolean, val busy: Boolean = false)

/** A new invite's link, shown once. */
data class CreatedLink(val url: String, val valid: String)

/** Settings → Invites. */
data class InvitesPane(
    val rows: List<InviteRow> = emptyList(),
    val loaded: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
    /** The create form shows (`users.invite` or `admin.users`). */
    val canCreate: Boolean = false,
    val expiryHours: Int = SettingsRules.DEFAULT_EXPIRY_HOURS,
    val created: CreatedLink? = null,
    val busy: Boolean = false,
) {
    val expiryOptions: List<PrefOption> get() = SettingsRules.EXPIRY_OPTIONS.map { PrefOption(it.first.toString(), it.second) }
}

/** A question the settings ask. */
sealed class SettingsDialog {
    /** Change password: the current one and the new one twice. */
    data class ChangePassword(val error: String? = null, val busy: Boolean = false) : SettingsDialog()

    /** Delete account: the password, or the username typed out. */
    data class DeleteAccount(val text: String, val hasPassword: Boolean, val placeholder: String, val error: String? = null, val busy: Boolean = false) :
        SettingsDialog()

    /** Remove picture? */
    data object RemovePicture : SettingsDialog()
}

/** What the settings show. */
data class SettingsState(
    val tab: SettingsTab = SettingsTab.PREFERENCES,
    val tabs: List<SettingsTab> = listOf(SettingsTab.PREFERENCES, SettingsTab.ACCOUNT, SettingsTab.SESSIONS, SettingsTab.ABOUT),
    val prefs: PrefsPane = PrefsPane(),
    val account: AccountPane = AccountPane(),
    val sessions: SessionsPane = SessionsPane(),
    val invites: InvitesPane = InvitesPane(),
    val about: AboutPane = AboutPane(),
    val dialog: SettingsDialog? = null,
)

/** The settings' view of the frame. */
interface SettingsHost {
    /** The signed-in user (`GET /api/me`), once known. */
    val me: Me?

    /** The user changed (display name, picture): the header and the people lists follow. */
    fun meChanged(me: Me)

    /** The preferences changed (loaded, chosen, or put back after a failed save): they apply at once. */
    fun prefsChanged(prefs: UserPrefs)

    /** This device is logged out (its own session revoked, or the account deleted). */
    fun signedOut()

    /** What Send diagnostics sends: the player's state, never a token or an address. */
    fun diagnostics(): JsonObject

    /** Where this device keeps the account's sign-in (Account shows a line when it is the desktop's encrypted file). */
    val tokenStorage: TokenStorageKind get() = TokenStorageKind.SYSTEM

    /** This install's device id (play on several devices); null: no This device section. */
    val deviceId: String? get() = null

    /** This device's name as the room's devices list has it; null while no room told it. */
    fun deviceName(): String? = null
}

/**
 * The user settings for one signed-in account. [load] reads the preferences (the frame does it at start, so debug mode
 * and the appearance apply); each tab loads its lists when it first shows ([open], [selectTab]). Runs on [scope].
 */
class SettingsViewModel(
    private val api: SettingsApi,
    private val scope: CoroutineScope,
    private val host: SettingsHost,
    /** Settings → Storage (null: no offline storage here, no tab). */
    val storage: StorageViewModel? = null,
) {
    private val mutable = MutableStateFlow(SettingsState())

    /** What the settings show. */
    val state: StateFlow<SettingsState> = mutable.asStateFlow()

    private var prefs: UserPrefs? = null

    /** The colour a slider is dragging, per field (the field's preview follows it until let go). */
    private val drafts = HashMap<ColourFieldKind, ColourPref>()
    private val tabsLoaded = HashSet<SettingsTab>()
    private var sessionsCursor: String? = null
    private var invitesCursor: String? = null

    // ---- Loading and tabs ----

    /** Reads the preferences from the server. */
    fun load() {
        scope.launch {
            try {
                val p = UserPrefs.parse(api.settings())
                prefs = p
                update { it.copy(prefs = it.prefs.copy(loaded = true, error = null)) }
                host.prefsChanged(p)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(prefs = it.prefs.copy(error = message(e))) }
            }
            redraw()
        }
    }

    /** The settings screen shows [section]'s tab (`invites`, …; null or unknown: Preferences). */
    fun open(section: String?) {
        val tabs = tabs()
        val tab = tabs.firstOrNull { it.section == section } ?: SettingsTab.PREFERENCES
        if (prefs == null && state.value.prefs.error != null) load()
        show(tab)
    }

    fun selectTab(tab: SettingsTab) {
        if (tab !in tabs()) return
        show(tab)
    }

    /** The user ([SettingsHost.me]) changed: the Account tab and the tabs follow. */
    fun hostChanged() = redraw()

    private fun show(tab: SettingsTab) {
        update { it.copy(tab = tab) }
        redraw()
        // The sizes are read each time the tab shows.
        if (tab == SettingsTab.STORAGE) storage?.let { it.start(); it.refresh() }
        // The server's version is read each time the tab shows (it may have been updated meanwhile).
        if (tab == SettingsTab.ABOUT) loadAbout()
        if (!tabsLoaded.add(tab)) {
            // Back on Account: a login may have been linked in the browser meanwhile.
            if (tab == SettingsTab.ACCOUNT) loadIdentities()
            return
        }
        when (tab) {
            SettingsTab.ACCOUNT -> loadIdentities()
            SettingsTab.SESSIONS -> loadSessions(reset = true)
            SettingsTab.INVITES -> loadInvites(reset = true)
            SettingsTab.PREFERENCES -> Unit
            SettingsTab.STORAGE -> Unit
            SettingsTab.ABOUT -> Unit
        }
    }

    private fun tabs(): List<SettingsTab> {
        val me = host.me
        val all = if (storage != null) SettingsTab.entries else SettingsTab.entries - SettingsTab.STORAGE
        return if (me != null && canInvite(me)) all else all - SettingsTab.INVITES
    }

    // ---- About ----

    private fun loadAbout() {
        update { it.copy(about = it.about.copy(server = serverAddress(), serverError = null)) }
        scope.launch {
            try {
                val info = api.serverInfo()
                update { it.copy(about = it.about.copy(serverVersion = AboutRules.serverVersion(info), serverError = null)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A version read earlier stays; else it's unknown.
                update {
                    val known = it.about.serverVersion.takeIf { v -> v != FrameViewModel.LOADING } ?: AboutRules.UNKNOWN
                    it.copy(about = it.about.copy(serverVersion = known, serverError = message(e)))
                }
            }
        }
    }

    private fun serverAddress(): String = api.absoluteUrl("/").trimEnd('/')

    // ---- Preferences ----

    fun setDoubleClick(value: String) = change { it.copy(doubleClickAlone = if (value == UserPrefs.QUEUE) UserPrefs.QUEUE else UserPrefs.PLAY) }

    fun setTheme(value: String) = change { it.copy(appearance = it.appearance.copy(theme = ThemePref.entries.firstOrNull { t -> t.wire == value } ?: ThemePref.SYSTEM)) }

    fun setLogo(value: String) = change { it.copy(appearance = it.appearance.copy(logo = if (value == LogoPref.FLAT.wire) LogoPref.FLAT else LogoPref.DEFAULT)) }

    fun setDebug(on: Boolean) = change { it.copy(debug = on) }

    /** A colour setting's choice: a named option, or Custom (from the colour shown now). */
    fun colourOption(kind: ColourFieldKind, option: String) {
        val p = prefs ?: return
        drafts.remove(kind)
        setColour(kind, ColourFields.choose(kind, p.appearance, option))
    }

    /** A colour setting's Default button. */
    fun colourDefault(kind: ColourFieldKind) {
        drafts.remove(kind)
        setColour(kind, ColourValue.Named(kind.defaultOption))
    }

    /** A preset swatch. */
    fun colourSwatch(kind: ColourFieldKind, index: Int) {
        val p = prefs ?: return
        drafts.remove(kind)
        setColour(kind, ColourValue.Custom(ColourFields.swatch(customOf(kind, p), index)))
    }

    /** Simple ↔ Advanced ([ColourFields.SIMPLE] / [ColourFields.ADVANCED]). */
    fun colourMode(kind: ColourFieldKind, mode: String) {
        val p = prefs ?: return
        val c = customOf(kind, p) ?: return
        drafts.remove(kind)
        setColour(kind, ColourValue.Custom(ColourFields.mode(c, mode == ColourFields.ADVANCED)))
    }

    /** A slider moves: only the field's preview follows (nothing is saved yet). */
    fun colourSlide(kind: ColourFieldKind, slider: ColourSlider, value: Int) {
        val p = prefs ?: return
        val c = drafts[kind] ?: customOf(kind, p) ?: return
        drafts[kind] = ColourFields.slide(c, slider, value)
        redraw()
    }

    /** A slider let go: the colour dragged to is saved (and applies everywhere). */
    fun colourSlideDone(kind: ColourFieldKind) {
        val d = drafts.remove(kind) ?: return
        setColour(kind, ColourValue.Custom(d))
    }

    private fun customOf(kind: ColourFieldKind, p: UserPrefs): ColourPref? = (ColourFields.valueOf(kind, p.appearance) as? ColourValue.Custom)?.colour

    private fun setColour(kind: ColourFieldKind, v: ColourValue) = change { it.copy(appearance = ColourFields.withValue(it.appearance, kind, v)) }

    /**
     * A change of the preferences: it applies at once (the host hears it), then `PATCH /api/me/settings` saves only the
     * keys that change; a failed save puts the old values back (`PrefsStore.set`).
     */
    private fun change(f: (UserPrefs) -> UserPrefs) {
        val current = prefs ?: return
        val next = f(current)
        val patch = SettingsRules.prefsPatch(current, next)
        if (patch == null) {
            redraw()
            return
        }
        prefs = next
        host.prefsChanged(next)
        update { it.copy(prefs = it.prefs.copy(status = SettingsRules.SAVING, error = null)) }
        redraw()
        scope.launch {
            try {
                val saved = UserPrefs.parse(api.patchSettings(patch))
                if (prefs === next) {
                    prefs = saved
                    if (saved != next) host.prefsChanged(saved)
                }
                update { it.copy(prefs = it.prefs.copy(status = SettingsRules.SAVED)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (prefs === next) {
                    prefs = current
                    host.prefsChanged(current)
                }
                update { it.copy(prefs = it.prefs.copy(status = null, error = message(e))) }
            }
            redraw()
        }
    }

    /**
     * Settings → This device's Save: the typed name ([io.siggi.togethertunes.shared.room.Devices.nameBody]; empty resets
     * it to the OS's name) goes to `PUT /api/me/devices/{deviceId}`; every open window's devices list follows.
     */
    fun saveDeviceName(typed: String) {
        val id = host.deviceId ?: return
        val pane = state.value.prefs.device ?: DevicePane()
        if (pane.busy) return
        update { it.copy(prefs = it.prefs.copy(device = pane.copy(name = typed, busy = true, status = SettingsRules.SAVING, error = null))) }
        scope.launch {
            try {
                val saved = api.setDeviceName(id, io.siggi.togethertunes.shared.room.Devices.nameBody(typed))
                update { it.copy(prefs = it.prefs.copy(device = (it.prefs.device ?: DevicePane()).copy(name = saved.orEmpty(), busy = false, status = SettingsRules.SAVED))) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(prefs = it.prefs.copy(device = (it.prefs.device ?: DevicePane()).copy(busy = false, status = null, error = message(e)))) }
            }
        }
    }

    /** Send diagnostics (debug mode): what the player did goes to the server log. */
    fun sendDiagnostics() {
        if (state.value.prefs.sendingDiagnostics) return
        update { it.copy(prefs = it.prefs.copy(sendingDiagnostics = true, diagnosticsStatus = null, diagnosticsError = null)) }
        scope.launch {
            try {
                api.sendDiagnostics(host.diagnostics())
                update { it.copy(prefs = it.prefs.copy(sendingDiagnostics = false, diagnosticsStatus = SettingsRules.DIAGNOSTICS_SENT)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(prefs = it.prefs.copy(sendingDiagnostics = false, diagnosticsError = message(e))) }
            }
        }
    }

    // ---- Account ----

    /** Saves the display name (`PATCH /api/me`). */
    fun saveDisplayName(name: String) {
        update { it.copy(account = it.account.copy(nameBusy = true, nameStatus = null, nameError = null)) }
        scope.launch {
            try {
                val me = api.setDisplayName(name.trim())
                host.meChanged(me)
                update { it.copy(account = it.account.copy(nameBusy = false, nameStatus = SettingsRules.NAME_SAVED)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(account = it.account.copy(nameBusy = false, nameError = message(e))) }
            }
            redraw()
        }
    }

    fun openChangePassword() = update { it.copy(dialog = SettingsDialog.ChangePassword(), account = it.account.copy(passwordStatus = null)) }

    /** Change password's Save: the new password twice must match; the server checks the current one. */
    fun changePassword(current: String, new: String, again: String) {
        val d = state.value.dialog as? SettingsDialog.ChangePassword ?: return
        if (d.busy) return
        if (new != again) {
            update { it.copy(dialog = d.copy(error = SettingsRules.PASSWORDS_DIFFER)) }
            return
        }
        update { it.copy(dialog = d.copy(error = null, busy = true)) }
        scope.launch {
            try {
                api.changePassword(current, new)
                update { it.copy(dialog = null, account = it.account.copy(passwordStatus = SettingsRules.PASSWORD_CHANGED)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { s -> s.copy(dialog = (s.dialog as? SettingsDialog.ChangePassword)?.copy(busy = false, error = message(e))) }
            }
        }
    }

    /** Closes the question shown (unless it is busy). */
    fun cancelDialog() {
        val d = state.value.dialog
        if (d is SettingsDialog.ChangePassword && d.busy) return
        if (d is SettingsDialog.DeleteAccount && d.busy) return
        update { it.copy(dialog = null) }
    }

    /** The crop dialog opens (a picture was picked): earlier messages go. */
    fun pictureChosen() = update { it.copy(account = it.account.copy(pictureStatus = null, pictureError = null, cropError = null)) }

    /** A picked file couldn't be read as a picture. */
    fun pictureUnreadable() = update { it.copy(account = it.account.copy(pictureError = SettingsRules.NOT_A_PICTURE)) }

    /**
     * The crop dialog's Save: [png] (the square, at most 512 px) goes to `PUT /api/me/avatar`; [onSaved] closes the
     * dialog. A failure stays in the dialog ([AccountPane.cropError]).
     */
    fun savePicture(png: ByteArray, onSaved: () -> Unit) {
        if (state.value.account.pictureBusy) return
        update { it.copy(account = it.account.copy(pictureBusy = true, cropError = null)) }
        scope.launch {
            try {
                val url = api.putAvatar(png)
                pictureChanged(url)
                update { it.copy(account = it.account.copy(pictureBusy = false, pictureStatus = SettingsRules.PICTURE_SAVED)) }
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(account = it.account.copy(pictureBusy = false, cropError = message(e))) }
            }
        }
    }

    fun askRemovePicture() = update { it.copy(dialog = SettingsDialog.RemovePicture, account = it.account.copy(pictureStatus = null, pictureError = null)) }

    /** Remove picture, confirmed. */
    fun removePicture() {
        update { it.copy(dialog = null, account = it.account.copy(pictureBusy = true)) }
        scope.launch {
            try {
                api.deleteAvatar()
                pictureChanged(null)
                update { it.copy(account = it.account.copy(pictureBusy = false, pictureStatus = SettingsRules.PICTURE_REMOVED)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(account = it.account.copy(pictureBusy = false, pictureError = message(e))) }
            }
        }
    }

    private fun pictureChanged(url: String?) {
        host.me?.let { host.meChanged(it.copy(avatarUrl = url)) }
        redraw()
    }

    private fun loadIdentities() {
        scope.launch {
            try {
                val mine = api.identities()
                val providers = api.providers()
                val linked = mine.items.map { it.provider.slug }.toSet()
                update {
                    it.copy(
                        account = it.account.copy(
                            identitiesLoaded = true,
                            identityError = null,
                            identities = mine.items.map { i ->
                                IdentityRow(
                                    i.id, SettingsRules.providerLabel(i.provider.displayName, i.provider.enabled), i.email.orEmpty(),
                                    dateTimeText(i.createdAt), i.lastLoginAt?.let(::dateTimeText).orEmpty(),
                                )
                            },
                            linkable = providers.filter { p -> p.slug !in linked }.map { p ->
                                ProviderLinkRow(p.displayName, api.absoluteUrl(SettingsRules.providerLinkUrl(p.startUrl)))
                            },
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(account = it.account.copy(identityError = message(e))) }
            }
        }
    }

    /** The linked logins again (back from linking one in the browser). */
    fun reloadIdentities() {
        if (SettingsTab.ACCOUNT in tabsLoaded) loadIdentities()
    }

    /** Removes a linked login. */
    fun removeIdentity(id: String) {
        update { it.copy(account = it.account.copy(identityError = null)) }
        scope.launch {
            try {
                api.removeIdentity(id)
                loadIdentities()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(account = it.account.copy(identityError = message(e))) }
            }
        }
    }

    /** Delete account…: the question with its password (or username) field. */
    fun openDeleteAccount() {
        val me = host.me ?: return
        val hasPassword = me.hasPassword
        update { it.copy(dialog = SettingsDialog.DeleteAccount(SettingsRules.deleteOwnText(hasPassword), hasPassword, if (hasPassword) "Password" else me.username)) }
    }

    /** Delete account, confirmed with [typed]: on success this device is signed out. */
    fun deleteAccount(typed: String) {
        val d = state.value.dialog as? SettingsDialog.DeleteAccount ?: return
        val me = host.me ?: return
        if (d.busy) return
        SettingsRules.checkOwn(d.hasPassword, typed, me.username)?.let { e ->
            update { it.copy(dialog = d.copy(error = e)) }
            return
        }
        update { it.copy(dialog = d.copy(error = null, busy = true)) }
        scope.launch {
            try {
                api.deleteAccount(SettingsRules.ownBody(d.hasPassword, typed))
                update { it.copy(dialog = null) }
                host.signedOut()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = SettingsRules.deleteError((e as? ApiException)?.code, message(e))
                update { s -> s.copy(dialog = (s.dialog as? SettingsDialog.DeleteAccount)?.copy(busy = false, error = text)) }
            }
        }
    }

    // ---- Sessions ----

    private fun loadSessions(reset: Boolean) {
        if (reset) sessionsCursor = null
        update { it.copy(sessions = it.sessions.copy(busy = true, error = null)) }
        scope.launch {
            try {
                val page = api.sessions(sessionsCursor)
                sessionsCursor = page.nextCursor
                val rows = page.items.map(::sessionRow)
                update { s -> s.copy(sessions = s.sessions.copy(rows = (if (reset) emptyList() else s.sessions.rows) + rows, loaded = true, hasMore = page.nextCursor != null, busy = false)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(sessions = it.sessions.copy(busy = false, error = message(e))) }
            }
        }
    }

    private fun sessionRow(s: SessionInfo) = SessionRow(
        s.id, SettingsRules.sessionDevice(s), SettingsRules.sessionKind(s), dateTimeText(s.createdAt), dateTimeText(s.lastSeenAt), dateTimeText(s.expiresAt), s.current,
    )

    fun loadMoreSessions() {
        if (sessionsCursor != null && !state.value.sessions.busy) loadSessions(reset = false)
    }

    /** Revoke (another session) or Log out (this device's: the app signs out). */
    fun revokeSession(id: String) {
        val row = state.value.sessions.rows.firstOrNull { it.id == id } ?: return
        if (row.current) {
            host.signedOut()
            return
        }
        setSessionBusy(id, true)
        scope.launch {
            try {
                api.revokeSession(id)
                update { s -> s.copy(sessions = s.sessions.copy(rows = s.sessions.rows.filter { it.id != id })) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setSessionBusy(id, false)
                update { it.copy(sessions = it.sessions.copy(error = message(e))) }
            }
        }
    }

    private fun setSessionBusy(id: String, busy: Boolean) =
        update { s -> s.copy(sessions = s.sessions.copy(error = null, rows = s.sessions.rows.map { if (it.id == id) it.copy(busy = busy) else it })) }

    /** Log out everywhere else. */
    fun revokeOtherSessions() {
        update { it.copy(sessions = it.sessions.copy(busy = true, error = null)) }
        scope.launch {
            try {
                api.revokeOtherSessions()
                loadSessions(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(sessions = it.sessions.copy(busy = false, error = message(e))) }
            }
        }
    }

    // ---- Invites ----

    private fun loadInvites(reset: Boolean) {
        if (reset) invitesCursor = null
        update { it.copy(invites = it.invites.copy(busy = true, error = null)) }
        scope.launch {
            try {
                val page = api.invites(invitesCursor)
                invitesCursor = page.nextCursor
                val rows = page.items.map(::inviteRow)
                update { s -> s.copy(invites = s.invites.copy(rows = (if (reset) emptyList() else s.invites.rows) + rows, loaded = true, hasMore = page.nextCursor != null, busy = false)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(invites = it.invites.copy(busy = false, loaded = true, error = message(e))) }
            }
        }
    }

    private fun inviteRow(inv: Invite): InviteRow {
        val showCreator = host.me?.permissions?.contains(ADMIN_USERS) == true
        val by = if (showCreator && inv.createdBy != null) " by " + inv.createdBy.name else ""
        return InviteRow(inv.id, inv.note.orEmpty(), SettingsRules.inviteStatusText(inv), dateTimeText(inv.createdAt) + by, dateTimeText(inv.expiresAt), SettingsRules.canRevoke(inv))
    }

    fun loadMoreInvites() {
        if (invitesCursor != null && !state.value.invites.busy) loadInvites(reset = false)
    }

    fun setInviteExpiry(hours: Int) = update { it.copy(invites = it.invites.copy(expiryHours = hours)) }

    /**
     * Create invite with [note] (one line, at most 200 characters): the link is shown once ([InvitesPane.created]);
     * [onCreated] clears the note field.
     */
    fun createInvite(note: String, onCreated: () -> Unit = {}) {
        val pane = state.value.invites
        if (pane.busy) return
        val body = SettingsRules.inviteBody(pane.expiryHours, note).getOrElse { e ->
            update { it.copy(invites = it.invites.copy(error = e.message)) }
            return
        }
        update { it.copy(invites = it.invites.copy(busy = true, error = null)) }
        scope.launch {
            try {
                val created = api.createInvite(body)
                update { it.copy(invites = it.invites.copy(created = CreatedLink(created.url, SettingsRules.inviteValidText(created.invite.expiresAt)))) }
                onCreated()
                loadInvites(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = if ((e as? ApiException)?.code == "too_many_invites") SettingsRules.TOO_MANY_INVITES else message(e)
                update { it.copy(invites = it.invites.copy(busy = false, error = text)) }
            }
        }
    }

    /** Revokes a pending invite (its row shows the new status). */
    fun revokeInvite(id: String) {
        update { s -> s.copy(invites = s.invites.copy(error = null, rows = s.invites.rows.map { if (it.id == id) it.copy(busy = true) else it })) }
        scope.launch {
            try {
                val updated = api.revokeInvite(id)
                val row = inviteRow(updated)
                update { s -> s.copy(invites = s.invites.copy(rows = s.invites.rows.map { if (it.id == id) row else it })) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { s -> s.copy(invites = s.invites.copy(error = message(e), rows = s.invites.rows.map { if (it.id == id) it.copy(busy = false) else it })) }
            }
        }
    }

    // ---- Drawing ----

    /**
     * Settings → This device: none without a device id; the name follows the room's devices list until the user saves
     * one here (then the saved name stays).
     */
    private fun devicePane(pane: DevicePane?): DevicePane? {
        if (host.deviceId == null) return null
        val listed = host.deviceName()
        val p = pane ?: DevicePane(name = listed.orEmpty())
        return if (listed != null && !p.busy && p.status == null && p.error == null) p.copy(name = listed) else p
    }

    private fun redraw() {
        val me = host.me
        val p = prefs
        val tabs = tabs()
        update { s ->
            s.copy(
                tabs = tabs,
                tab = if (s.tab in tabs) s.tab else SettingsTab.PREFERENCES,
                prefs = s.prefs.copy(
                    prefs = p ?: UserPrefs.DEFAULT,
                    colours = if (p == null) emptyList() else ColourFieldKind.entries.map { k -> ColourFields.state(k, p.appearance, drafts[k]) },
                    device = devicePane(s.prefs.device),
                ),
                account = (if (me == null) {
                    s.account
                } else {
                    val url = me.avatarUrl
                    s.account.copy(
                        userId = me.id,
                        username = me.username,
                        roles = me.roles.joinToString(", "),
                        displayName = me.displayName,
                        name = me.name.ifEmpty { me.displayName }.ifEmpty { me.username },
                        avatarUrl = url?.let { api.absoluteUrl(it) },
                        hasPassword = me.hasPassword,
                    )
                }).copy(tokenNotice = if (host.tokenStorage == TokenStorageKind.ENCRYPTED_FILE) SettingsRules.TOKEN_FILE_NOTICE else null),
                invites = s.invites.copy(canCreate = me != null && me.kind.ifEmpty { ActorKind.USER } == ActorKind.USER && (CAN_INVITE in me.permissions || ADMIN_USERS in me.permissions)),
            )
        }
    }

    private inline fun update(f: (SettingsState) -> SettingsState) {
        mutable.value = f(mutable.value)
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message?.ifEmpty { null } ?: e.message ?: FrameViewModel.ERROR

    private companion object {
        const val ADMIN_USERS = "admin.users" // not-ui
        const val CAN_INVITE = "users.invite" // not-ui
    }
}

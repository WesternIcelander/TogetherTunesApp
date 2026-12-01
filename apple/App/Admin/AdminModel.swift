import Shared
import SwiftUI
import UniformTypeIdentifiers

// Administration for SwiftUI: the shared AdminViewModel and its sections' view models (Users with the user's panel and
// Import a music library, Guests, Roles, Login providers, the Audit log; Settings, Fonts, Card images and Jobs), their
// states, and what the pickers need (the user's picture and its crop; the file dialog for zips, fonts and card images).
// One per frame. Every rule is the server's: the screens only show what it answers.

let AR = AdminRules.shared
let SAR = ServerAdminRules.shared
let LIR = LibraryImportRules.shared

extension AdminUserRow: @retroactive Identifiable {}
extension AdminGuestRow: @retroactive Identifiable {}
extension AuditRow: @retroactive Identifiable {}
extension ScriptFontRow: @retroactive Identifiable {}

/// What Administration's file dialog picks.
enum AdminFileKind {
    /// A music library export's zip.
    case zip
    /// A TrueType or OpenType font.
    case font
    /// A PNG or JPEG card image.
    case cardImage

    var types: [UTType] {
        switch self {
        case .zip: return [.zip]
        case .font: return [.font, UTType("public.truetype-ttf-font"), UTType("public.opentype-font")].compactMap { $0 }
        case .cardImage: return [.png, .jpeg]
        }
    }
}

/// A file dialog waiting to show, and what gets the file.
struct AdminFilePick {
    let kind: AdminFileKind
    let then: (UploadSource) -> Void
}

@MainActor
final class AdminModel: ObservableObject {
    let vm: AdminViewModel
    @Published private(set) var state: AdminState
    @Published private(set) var users: AdminUsersState
    @Published private(set) var guests: AdminGuestsState
    @Published private(set) var roles: AdminRolesState
    @Published private(set) var providers: AdminProvidersState
    @Published private(set) var audit: AdminAuditState
    @Published private(set) var settings: AdminSettingsState?
    @Published private(set) var fonts: AdminFontsState?
    @Published private(set) var cards: AdminCardsState?
    /// Jobs: the Encodes screen's model over every job.
    let jobs: EncodesModel?

    /// The user's picture being cropped (the crop sheet shows while set).
    @Published var cropping: CroppingPicture?
    /// The photo picker (iOS 16+) or the photo library (iOS 15) shows.
    @Published var photoPicker = false
    @Published var legacyPhotoPicker = false
    /// The file dialog shows while set (the user's picture on the Mac, zips, fonts, card images).
    @Published var filePick: AdminFilePick?
    /// The Mac's picture dialog (images).
    @Published var pictureFileImporter = false

    private var importers: [String: LibraryImportModel] = [:]
    private var tasks: [Task<Void, Never>] = []

    init(vm: AdminViewModel) {
        self.vm = vm
        state = vm.state.value
        users = vm.users.state.value
        guests = vm.guests.state.value
        roles = vm.roles.state.value
        providers = vm.providers.state.value
        audit = vm.audit.state.value
        settings = vm.settings?.state.value
        fonts = vm.fonts?.state.value
        cards = vm.cards?.state.value
        jobs = vm.jobs.map { EncodesModel(vm: $0) }
        // The newest state, not the one emitted (a typed field keeps its text).
        tasks.append(Task { [weak self, vm] in for await _ in vm.state { self?.state = vm.state.value } })
        tasks.append(Task { [weak self, vm] in for await _ in vm.users.state { self?.users = vm.users.state.value } })
        tasks.append(Task { [weak self, vm] in for await _ in vm.guests.state { self?.guests = vm.guests.state.value } })
        tasks.append(Task { [weak self, vm] in for await _ in vm.roles.state { self?.roles = vm.roles.state.value } })
        tasks.append(Task { [weak self, vm] in for await _ in vm.providers.state { self?.providers = vm.providers.state.value } })
        tasks.append(Task { [weak self, vm] in for await _ in vm.audit.state { self?.audit = vm.audit.state.value } })
        if let s = vm.settings {
            tasks.append(Task { [weak self, s] in for await _ in s.state { self?.settings = s.state.value } })
        }
        if let f = vm.fonts {
            tasks.append(Task { [weak self, f] in for await _ in f.state { self?.fonts = f.state.value } })
        }
        if let c = vm.cards {
            tasks.append(Task { [weak self, c] in for await _ in c.state { self?.cards = c.state.value } })
        }
    }

    /// Takes every state at once (after an action, so a typed field keeps its text).
    private func refresh() {
        state = vm.state.value
        users = vm.users.state.value
        guests = vm.guests.state.value
        roles = vm.roles.state.value
        providers = vm.providers.state.value
        audit = vm.audit.state.value
        settings = vm.settings?.state.value
        fonts = vm.fonts?.state.value
        cards = vm.cards?.state.value
    }

    /// Calls `action` on Administration and takes its states at once.
    func run(_ action: (AdminViewModel) -> Void) {
        action(vm)
        refresh()
    }

    func runUsers(_ action: (AdminUsersViewModel) -> Void) { action(vm.users); refresh() }
    func runGuests(_ action: (AdminGuestsViewModel) -> Void) { action(vm.guests); refresh() }
    func runRoles(_ action: (AdminRolesViewModel) -> Void) { action(vm.roles); refresh() }
    func runProviders(_ action: (AdminProvidersViewModel) -> Void) { action(vm.providers); refresh() }
    func runAudit(_ action: (AdminAuditViewModel) -> Void) { action(vm.audit); refresh() }

    func runSettings(_ action: (AdminSettingsViewModel) -> Void) {
        guard let s = vm.settings else { return }
        action(s)
        refresh()
    }

    func runFonts(_ action: (AdminFontsViewModel) -> Void) {
        guard let f = vm.fonts else { return }
        action(f)
        refresh()
    }

    func runCards(_ action: (AdminCardsViewModel) -> Void) {
        guard let c = vm.cards else { return }
        action(c)
        refresh()
    }

    /// Import a music library of `userId`'s panel (one per user, kept while Administration lives).
    func importer(_ userId: String) -> LibraryImportModel {
        if let m = importers[userId] { return m }
        let m = LibraryImportModel(vm: vm.users.importer(userId: userId))
        importers[userId] = m
        return m
    }

    // ---- Files ----

    /// Picks a file of `kind` (the file dialog), then hands it to `then`. UI tests name the file to "pick" in
    /// `TT_UITEST_ADMIN_FILE` (debug builds), since the system dialog can't be driven.
    func pickFile(_ kind: AdminFileKind, _ then: @escaping (UploadSource) -> Void) {
        #if DEBUG
        if let path = ProcessInfo.processInfo.environment["TT_UITEST_ADMIN_FILE"], !path.isEmpty {
            then(AppleFileUploadSource(url: URL(fileURLWithPath: path)))
            return
        }
        #endif
        filePick = AdminFilePick(kind: kind, then: then)
    }

    // ---- The user's picture ----

    /// Change picture…: the photo library on iOS (the system photo picker; iOS 15 the older one), the file dialog on
    /// the Mac. UI tests name a file to "pick" in `TT_UITEST_AVATAR_FILE` (debug builds).
    func pickPicture() {
        #if DEBUG
        if let path = ProcessInfo.processInfo.environment["TT_UITEST_AVATAR_FILE"], !path.isEmpty {
            picked(try? Data(contentsOf: URL(fileURLWithPath: path)))
            return
        }
        #endif
        #if os(iOS)
        if #available(iOS 16, *) { photoPicker = true } else { legacyPhotoPicker = true }
        #else
        pictureFileImporter = true
        #endif
    }

    /// A picture file picked in the file dialog.
    func pickedPictureFile(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        Task.detached(priority: .userInitiated) {
            let data = try? Data(contentsOf: url)
            if scoped { url.stopAccessingSecurityScopedResource() }
            await MainActor.run { self.picked(data) }
        }
    }

    /// A picture's bytes (nil: it couldn't be read): decoded (EXIF orientation applied), then the crop sheet.
    func picked(_ data: Data?) {
        Task.detached(priority: .userInitiated) {
            let image = data.flatMap(PictureCodec.decode)
            await MainActor.run {
                if let image {
                    self.runUsers { $0.pictureChosen() }
                    self.cropping = CroppingPicture(image: image)
                } else {
                    self.runUsers { $0.pictureUnreadable() }
                }
            }
        }
    }

    /// The crop sheet's Save: the square as a PNG (at most 512 px) goes up; the sheet closes once it is saved.
    func savePicture(_ crop: Crop) {
        guard let picture = cropping else { return }
        Task.detached(priority: .userInitiated) {
            let png = PictureCodec.png(picture.image, crop: crop)
            await MainActor.run {
                guard let png else {
                    self.cropping = nil
                    self.runUsers { $0.pictureUnreadable() }
                    return
                }
                self.runUsers { vm in
                    vm.savePicture(png: bytesOfData(data: png)) { [weak self] in
                        if self?.cropping?.id == picture.id { self?.cropping = nil }
                    }
                }
            }
        }
    }

    deinit {
        for t in tasks { t.cancel() }
    }
}

/// Import a music library for one user: the shared `LibraryImportViewModel` and its state.
@MainActor
final class LibraryImportModel: ObservableObject {
    let vm: LibraryImportViewModel
    @Published private(set) var state: LibraryImportState
    private var task: Task<Void, Never>?

    init(vm: LibraryImportViewModel) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await _ in vm.state { self?.state = vm.state.value }
        }
    }

    func run(_ action: (LibraryImportViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    deinit { task?.cancel() }
}

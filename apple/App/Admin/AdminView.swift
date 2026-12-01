import Shared
import SwiftUI
#if os(iOS)
import PhotosUI
#endif

// Administration (the web's `/admin/`; `admin.ts`), drawn from the shared AdminViewModel with native controls. The
// wide layout (the account menu's Administration in the middle) is a split: the sections the user's permissions
// allow in a sidebar-style list on the left, the open section beside it (the users table with the user's panel beside
// it, `Table` for the users and the audit log on macOS and iPad from iPadOS 16). The narrow layout (the Account tab's
// screen, and the stack on iPhone) is one `Form`: the sections in a menu at its top, the open section below it (a
// user's panel in place of the list, with "All users" to go back). Settings are a `Form`; the files (a library's zip,
// fonts, card images) come from the file dialog (`fileImporter`).

/// Administration in the middle (wide) or as an Account tab screen (narrow).
struct AdminScreen: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        Group {
            if wide {
                // The middle's own width decides (an iPad in portrait with both side columns leaves little): the
                // split from 700 pt, the users' panel beside the list only where both fit.
                GeometryReader { geo in
                    let split = geo.size.width >= 700
                    Group {
                        if split {
                            HStack(spacing: 0) {
                                AdminSectionList(admin: admin)
                                    .frame(width: 210)
                                Divider()
                                AdminSectionView(frame: frame, admin: admin, wide: true, panelBeside: geo.size.width - 211 >= 780)
                                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                            }
                        } else {
                            AdminSectionView(frame: frame, admin: admin, wide: false, panelBeside: false)
                        }
                    }
                    .frame(width: geo.size.width, height: geo.size.height)
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("frame.middle")
            } else {
                AdminSectionView(frame: frame, admin: admin, wide: false, panelBeside: false)
            }
        }
        .adminFiles(admin)
    }
}

/// The wide layout's sections, as a sidebar-style list (the Mac's title above it).
private struct AdminSectionList: View {
    @ObservedObject var admin: AdminModel

    var body: some View {
        let s = admin.state
        List {
            #if os(macOS)
            Text(AR.TITLE)
                .font(.title2.weight(.bold))
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("middle.title")
            #endif
            if let message = s.message {
                Text(message).foregroundColor(.secondary).accessibilityIdentifier("admin.message")
            }
            ForEach(s.sections, id: \.self) { section in
                Button {
                    admin.run { $0.select(section: section) }
                } label: {
                    HStack {
                        Text(section.label)
                            .fontWeight(s.section == section ? .semibold : .regular)
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .foregroundColor(s.section == section ? .accentColor : .primary)
                .listRowBackground(s.section == section ? Color.accentColor.opacity(0.15) : nil)
                .accessibilityAddTraits(s.section == section ? .isSelected : [])
                .accessibilityIdentifier("admin.tab." + section.name)
            }
        }
        .adminSidebarListStyle()
    }
}

/// The narrow layout's section menu (and what shows when no section does), at the top of the section's form.
struct AdminNarrowHeader: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        let s = admin.state
        if !wide {
            Section {
                if let message = s.message {
                    Text(message).foregroundColor(.secondary).accessibilityIdentifier("admin.message")
                }
                if !s.sections.isEmpty {
                    Picker(AR.TITLE, selection: Binding(
                        get: { s.section ?? s.sections[0] },
                        set: { v in admin.run { $0.select(section: v) } }
                    )) {
                        ForEach(s.sections, id: \.self) { section in
                            Text(section.label).tag(section)
                        }
                    }
                    .pickerStyle(.menu)
                    .accessibilityIdentifier("admin.tabs")
                }
            }
        }
    }
}

/// The open section.
private struct AdminSectionView: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel
    let wide: Bool
    /// The user's panel shows beside the users (else in their place).
    let panelBeside: Bool

    var body: some View {
        switch admin.state.section {
        case .users: AdminUsersSection(frame: frame, admin: admin, wide: wide, panelBeside: panelBeside)
        case .guests: AdminGuestsSection(admin: admin, wide: wide)
        case .roles: AdminRolesSection(admin: admin, wide: wide)
        case .providers: AdminProvidersSection(admin: admin, wide: wide)
        case .audit: AdminAuditSection(admin: admin, wide: wide)
        case .settings: AdminSettingsSection(admin: admin, wide: wide)
        case .fonts: AdminFontsSection(admin: admin, wide: wide)
        case .cards: AdminCardsSection(frame: frame, admin: admin, wide: wide)
        case .jobs:
            if let jobs = admin.jobs {
                EncodesScreen(frame: frame, encodes: jobs, wide: wide, embedded: true) {
                    AdminNarrowHeader(admin: admin, wide: wide)
                    Section {
                        AdminHeading(text: SAR.JOBS_TITLE)
                    }
                }
                .id("jobs")
            }
        case nil:
            AdminForm(admin: admin, wide: wide, id: "admin.none") { EmptyView() }
        }
    }
}

// ---- Small parts shared by the sections ----

/// A section's `Form` (grouped on the Mac), with the narrow layout's section menu at its top.
struct AdminForm<Content: View>: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool
    let id: String
    @ViewBuilder let content: () -> Content

    var body: some View {
        Form {
            AdminNarrowHeader(admin: admin, wide: wide)
            content()
        }
        .adminFormStyle()
        .frame(maxWidth: wide ? 900 : .infinity)
        .frame(maxWidth: .infinity)
        .accessibilityIdentifier(id)
    }
}

/// A heading inside a form.
struct AdminHeading: View {
    let text: String
    var id: String?

    var body: some View {
        Text(text)
            .font(.headline)
            .foregroundColor(.primary)
            .textCase(nil)
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier(id ?? "")
    }
}

/// A line in the error colour.
struct AdminError: View {
    let text: String
    let id: String

    init(_ text: String, id: String) {
        self.text = text
        self.id = id
    }

    var body: some View {
        Text(text).foregroundColor(.red).accessibilityIdentifier(id)
    }
}

/// A secondary line.
struct AdminMuted: View {
    let text: String
    var id: String?

    init(_ text: String, id: String? = nil) {
        self.text = text
        self.id = id
    }

    var body: some View {
        Text(text).foregroundColor(.secondary).accessibilityIdentifier(id ?? "")
    }
}

/// A small secondary line.
struct AdminSmall: View {
    let text: String
    var id: String?

    init(_ text: String, id: String? = nil) {
        self.text = text
        self.id = id
    }

    var body: some View {
        Text(text).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id ?? "")
    }
}

/// What the last action did and why it failed.
struct AdminNotice: View {
    let notice: String?
    let error: String?
    let prefix: String

    var body: some View {
        if let notice { Text(notice).accessibilityIdentifier(prefix + ".notice") }
        if let error { AdminError(error, id: prefix + ".error") }
    }
}

/// A search field with its button (Return searches too).
struct AdminSearchField: View {
    let placeholder: String
    let id: String
    let initial: String
    let onSearch: (String) -> Void
    @State private var text: String

    init(placeholder: String, id: String, initial: String, onSearch: @escaping (String) -> Void) {
        self.placeholder = placeholder
        self.id = id
        self.initial = initial
        self.onSearch = onSearch
        _text = State(initialValue: initial)
    }

    var body: some View {
        HStack {
            TextField(placeholder, text: $text)
                .plainEntry()
                .onSubmit { onSearch(text) }
                .accessibilityIdentifier(id)
            Button(AR.SEARCH) { onSearch(text) }
                .buttonStyle(.bordered)
                .accessibilityIdentifier(id + ".go")
        }
    }
}

/// Load more under a list.
struct AdminLoadMore: View {
    let visible: Bool
    let busy: Bool
    let id: String
    let action: () -> Void

    var body: some View {
        if visible {
            Button(AR.LOAD_MORE, action: action)
                .disabled(busy)
                .accessibilityIdentifier(id)
        }
    }
}

/// A table's height inside a scrolling page: its rows (at least three) and the header, at most `max`.
func adminTableHeight(rows: Int, rowHeight: CGFloat? = nil, max: CGFloat = 640) -> CGFloat {
    #if os(macOS)
    let row = rowHeight ?? 28
    let header: CGFloat = 32
    #else
    let row = rowHeight ?? 48
    let header: CGFloat = 44
    #endif
    return min(max, header + CGFloat(Swift.max(rows, 3)) * row + 8)
}

extension View {
    @ViewBuilder
    func adminFormStyle() -> some View {
        #if os(macOS)
        formStyle(.grouped)
        #else
        self
        #endif
    }

    @ViewBuilder
    fileprivate func adminSidebarListStyle() -> some View {
        #if os(macOS)
        listStyle(.sidebar)
        #else
        listStyle(.insetGrouped)
        #endif
    }

    /// A field for names, paths and ids: no autocorrection or capitals.
    func plainEntry() -> some View {
        #if os(iOS)
        return textInputAutocapitalization(.never).disableAutocorrection(true)
        #else
        return disableAutocorrection(true)
        #endif
    }

    /// Administration's file dialog, the user's picture pickers and the crop sheet.
    func adminFiles(_ admin: AdminModel) -> some View {
        modifier(AdminFilesModifier(admin: admin))
    }
}

private struct AdminFilesModifier: ViewModifier {
    @ObservedObject var admin: AdminModel

    func body(content: Content) -> some View {
        content
            .background(
                Color.clear.fileImporter(
                    isPresented: Binding(get: { admin.filePick != nil }, set: { if !$0 { admin.filePick = nil } }),
                    allowedContentTypes: admin.filePick?.kind.types ?? [.data]
                ) { result in
                    let pick = admin.filePick
                    admin.filePick = nil
                    guard let pick, case let .success(url) = result else { return }
                    pick.then(AppleFileUploadSource(url: url))
                }
            )
            .background(
                Color.clear.fileImporter(isPresented: $admin.pictureFileImporter, allowedContentTypes: [.image]) { result in
                    if case let .success(url) = result { admin.pickedPictureFile(url) }
                }
            )
            .background(
                Color.clear.sheet(item: Binding(get: { admin.cropping }, set: { admin.cropping = $0 })) { _ in
                    AdminCropSheetHost(admin: admin)
                }
            )
            .background(photoPickers)
    }

    @ViewBuilder
    private var photoPickers: some View {
        #if os(iOS)
        if #available(iOS 16, *) {
            Color.clear.modifier(AdminPhotosPicker(admin: admin))
        } else {
            Color.clear.sheet(isPresented: $admin.legacyPhotoPicker) {
                LegacyPhotoPicker(
                    onPicked: { data, _ in
                        admin.legacyPhotoPicker = false
                        admin.picked(data)
                    },
                    onCancel: { admin.legacyPhotoPicker = false }
                )
                .ignoresSafeArea()
            }
        }
        #else
        EmptyView()
        #endif
    }
}

/// The crop sheet for a user's picture, following the panel's busy flag and error while it shows.
private struct AdminCropSheetHost: View {
    @ObservedObject var admin: AdminModel

    var body: some View {
        if let picture = admin.cropping {
            AvatarCropSheet(
                picture: picture,
                error: admin.users.panel?.cropError,
                busy: admin.users.panel?.pictureBusy ?? false,
                onCancel: { admin.cropping = nil },
                onSave: { admin.savePicture($0) }
            )
            .id(picture.id)
        }
    }
}

#if os(iOS)
/// iOS 16+: the system photo picker, images only, in a compatible format (a HEIC photo comes as JPEG).
@available(iOS 16, *)
private struct AdminPhotosPicker: ViewModifier {
    @ObservedObject var admin: AdminModel
    @State private var item: PhotosPickerItem?

    func body(content: Content) -> some View {
        content
            .photosPicker(isPresented: $admin.photoPicker, selection: $item, matching: .images, preferredItemEncoding: .compatible)
            .onChange(of: item) { picked in
                guard let picked else { return }
                item = nil
                Task {
                    let data = try? await picked.loadTransferable(type: Data.self)
                    admin.picked(data)
                }
            }
    }
}
#endif

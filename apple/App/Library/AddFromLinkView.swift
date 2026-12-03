import Shared
import SwiftUI

// "Add from link" (the web's `addlink.ts` with the classify prompt of `classifyprompt.ts`) on the shared
// `AddFromLinkViewModel`: a sheet with the link field and the generic hint (never naming a service), the show fields
// of a dropped link on Shows, the lookup's stages with their seconds and the server's errors, Cancel and Add. When the
// server asks for a type, the "Media type" sheet comes over it: the question naming the link, the types (a checkmark
// list on iOS, radio buttons on the Mac), the show fields for a show episode, Leave uncategorized, Cancel and Add to
// library. Alerts can't hold several fields or a status line, so both are sheets (forms).

/// The Add from link texts (shared).
let AT = AddFromLinkViewModel.companion

/// The frame's Add from link view model for SwiftUI: its state, kept in step with the fields as they are typed.
@MainActor
final class AddLinkModel: ObservableObject {
    let vm: AddFromLinkViewModel
    @Published private(set) var state: AddLinkState
    private var task: Task<Void, Never>?

    init(vm: AddFromLinkViewModel) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await s in vm.state { self?.state = s }
        }
    }

    /// A field's binding: the view model's value, and an edit goes to it (its state changes at once, so the field
    /// never shows an older value while the flow catches up).
    func binding(_ get: @escaping (AddLinkState) -> String, _ set: @escaping (String) -> Void) -> Binding<String> {
        Binding(get: { get(self.state) }, set: { [weak self] v in
            set(v)
            if let self { self.state = self.vm.state.value }
        })
    }

    /// Calls `action` on the view model and takes its state at once.
    func run(_ action: (AddFromLinkViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    deinit { task?.cancel() }
}

extension View {
    /// The Add from link sheet (and the classify sheet over it) of the frame's view model.
    @ViewBuilder
    func addLinkDialogs(_ model: FrameModel) -> some View {
        #if APP_STORE
        // A store build has no Add from link (PLAN.md A12; StoreBuild in shared): the sheets aren't compiled in.
        self
        #else
        if let addLink = model.addLink {
            modifier(AddLinkDialogsModifier(model: addLink))
        } else {
            self
        }
        #endif
    }
}

#if !APP_STORE

private struct AddLinkDialogsModifier: ViewModifier {
    @ObservedObject var model: AddLinkModel

    func body(content: Content) -> some View {
        content.sheet(isPresented: Binding(get: { model.state.open }, set: { if !$0 && model.state.open { model.run { $0.cancel() } } })) {
            AddLinkSheet(model: model)
        }
    }
}

// ---- The Add from link sheet ----

private struct AddLinkSheet: View {
    @ObservedObject var model: AddLinkModel
    @FocusState private var urlFocused: Bool

    var body: some View {
        let s = model.state
        DialogContainer(
            title: AT.TITLE,
            okLabel: AT.ADD,
            okEnabled: s.canSubmit,
            okId: "addLink.add",
            cancelId: "addLink.cancel",
            onOK: { model.run { $0.submit() } },
            onCancel: { model.run { $0.cancel() } }
        ) {
            Form {
                Section {
                    TextField(AT.LINK_LABEL, text: model.binding({ $0.url }, { model.vm.setUrl(text: $0) }), prompt: Text(AT.PLACEHOLDER))
                        .focused($urlFocused)
                        .disabled(s.busy)
                        .disableAutocorrection(true)
                        #if os(iOS)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .submitLabel(.go)
                        #endif
                        .onSubmit { model.run { $0.submit() } }
                        .accessibilityIdentifier("addLink.url")
                } header: {
                    Text(s.prompt).accessibilityIdentifier("addLink.prompt")
                } footer: {
                    Text(AT.HINT).accessibilityIdentifier("addLink.hint")
                }
                if s.showFields {
                    ShowFieldsSection(
                        prefix: "addLink",
                        name: model.binding({ $0.show.showName }, { model.vm.setShowName(text: String($0.prefix(300))) }),
                        season: model.binding({ $0.show.season }, { model.vm.setSeason(text: $0) }),
                        episode: model.binding({ $0.show.episode }, { model.vm.setEpisode(text: $0) })
                    )
                    .disabled(s.busy)
                }
                if s.status != nil || s.error != nil {
                    Section {
                        if let status = s.status {
                            Text(status).foregroundColor(.secondary).accessibilityIdentifier("addLink.status")
                        }
                        if let error = s.error {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("addLink.error")
                        }
                    }
                }
            }
        }
        .onAppear {
            // Focus the field once the sheet is up (it can't take the focus while it slides in).
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { urlFocused = true }
        }
        .sheet(isPresented: Binding(get: { model.state.classify != nil }, set: { if !$0 && model.state.classify != nil { model.run { $0.cancelClassify() } } })) {
            ClassifySheet(model: model)
        }
    }
}

// ---- The classify sheet ----

private struct ClassifySheet: View {
    @ObservedObject var model: AddLinkModel

    var body: some View {
        // The last question stays while the sheet slides away.
        if let c = model.state.classify {
            DialogContainer(
                title: AT.MEDIA_TYPE,
                okLabel: AT.ADD_TO_LIBRARY,
                okEnabled: true,
                okId: "classify.ok",
                cancelId: "classify.cancel",
                onOK: { model.run { $0.submitClassify() } },
                onCancel: { model.run { $0.cancelClassify() } }
            ) {
                Form {
                    Section {
                        ForEach(c.types, id: \.type) { t in
                            TypeRow(label: t.label, selected: c.fields.mediaType == t.type) {
                                model.run { $0.setClassifyType(type: t.type) }
                            }
                            .accessibilityIdentifier("classify.type." + t.type)
                        }
                    } header: {
                        Text(c.question).textCase(nil).accessibilityIdentifier("classify.question")
                    }
                    if c.showFieldsShown {
                        ShowFieldsSection(
                            prefix: "classify",
                            name: model.binding({ $0.classify?.fields.showName ?? "" }, { model.vm.setClassifyShowName(text: String($0.prefix(300))) }),
                            season: model.binding({ $0.classify?.fields.season ?? "" }, { model.vm.setClassifySeason(text: $0) }),
                            episode: model.binding({ $0.classify?.fields.episode ?? "" }, { model.vm.setClassifyEpisode(text: $0) })
                        )
                    }
                    if let error = c.error {
                        Section {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("classify.error")
                        }
                    }
                    if c.allowLeave {
                        Section {
                            Button(AT.LEAVE_UNCATEGORIZED) { model.run { $0.leaveUncategorized() } }
                                .accessibilityIdentifier("classify.leave")
                        } footer: {
                            Text(AT.LEAVE_HINT)
                        }
                    }
                }
            }
        }
    }
}
#endif

/// One media type: a checkmark row on iOS, a radio button on the Mac (none chosen is the web's "Choose…"). Also the item page's classify sheet.
struct TypeRow: View {
    let label: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack {
                #if os(macOS)
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .foregroundColor(selected ? .accentColor : .secondary)
                Text(label)
                Spacer()
                #else
                Text(label).foregroundColor(.primary)
                Spacer()
                if selected {
                    Image(systemName: "checkmark").foregroundColor(.accentColor)
                }
                #endif
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Show name, season ("none" when empty) and episode.
struct ShowFieldsSection: View {
    let prefix: String
    let name: Binding<String>
    let season: Binding<String>
    let episode: Binding<String>

    var body: some View {
        Section {
            TextField(AT.SHOW_NAME, text: name)
                .accessibilityIdentifier(prefix + ".showName")
            TextField(AT.SEASON, text: season, prompt: Text(AT.SEASON_PLACEHOLDER))
                #if os(iOS)
                .keyboardType(.numberPad)
                #endif
                .accessibilityIdentifier(prefix + ".season")
            TextField(AT.EPISODE, text: episode)
                #if os(iOS)
                .keyboardType(.numberPad)
                #endif
                .accessibilityIdentifier(prefix + ".episode")
        }
    }
}

// ---- The dialog's frame ----

/// A sheet's frame: iOS a navigation bar with the title, Cancel and the OK button; the Mac the title above the form
/// and the buttons under it (Escape cancels, Return presses OK).
struct DialogContainer<Content: View>: View {
    let title: String
    /// nil: only Cancel (e.g. a list whose rows act).
    let okLabel: String?
    let okEnabled: Bool
    let okId: String
    let cancelId: String
    let onOK: () -> Void
    let onCancel: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        #if os(iOS)
        NavigationView {
            content()
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(AT.CANCEL, action: onCancel).accessibilityIdentifier(cancelId)
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        if let okLabel {
                            Button(okLabel, action: onOK).disabled(!okEnabled).accessibilityIdentifier(okId)
                        }
                    }
                }
        }
        .navigationViewStyle(.stack)
        #else
        VStack(alignment: .leading, spacing: 0) {
            Text(title).font(.headline).padding([.top, .horizontal], 20)
            content().formStyle(.grouped)
            HStack {
                Spacer()
                Button(AT.CANCEL, action: onCancel)
                    .keyboardShortcut(.cancelAction)
                    .accessibilityIdentifier(cancelId)
                if let okLabel {
                    Button(okLabel, action: onOK)
                        .keyboardShortcut(.defaultAction)
                        .disabled(!okEnabled)
                        .accessibilityIdentifier(okId)
                }
            }
            .padding([.bottom, .horizontal], 20)
        }
        .frame(minWidth: 440, idealWidth: 480, minHeight: 300)
        #endif
    }
}

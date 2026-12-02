import Shared
import SwiftUI

let SR = SettingsRules.shared
let CF = ColourFields.shared
/// Settings → Storage's texts (shared).
let STR = StorageRules.shared

/// The user settings for SwiftUI: the shared `SettingsViewModel` and its state, plus the crop dialog's picture (the
/// picture chosen, until it is saved or cancelled). One per frame; the wide middle, the narrow Account tab and the
/// Mac's Settings window all show it.
@MainActor
final class SettingsModel: ObservableObject {
    let vm: SettingsViewModel
    @Published private(set) var state: SettingsState
    /// The picture being cropped (the crop sheet shows while set).
    @Published var cropping: CroppingPicture?
    /// The photo picker (iOS 16+) or the photo library (iOS 15) shows.
    @Published var photoPicker = false
    @Published var legacyPhotoPicker = false
    /// The file dialog shows.
    @Published var fileImporter = false
    /// Settings → Storage (nil: no offline storage here, no tab).
    let storage: StorageModel?
    private var task: Task<Void, Never>?

    init(vm: SettingsViewModel) {
        self.vm = vm
        storage = vm.storage.map { StorageModel(vm: $0) }
        state = vm.state.value
        task = Task { [weak self, vm] in
            // The newest state, not the one emitted (a typed field keeps its text).
            for await _ in vm.state { self?.state = vm.state.value }
        }
    }

    /// Calls `action` on the view model and takes its state at once.
    func run(_ action: (SettingsViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    // ---- Profile picture ----

    /// Change picture…: the photo library on iOS (the system photo picker; iOS 15 the older one), the file dialog on
    /// the Mac. UI tests name a file to "pick" in `TT_UITEST_AVATAR_FILE` (debug builds), since the pickers can't be
    /// driven.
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
        fileImporter = true
        #endif
    }

    /// A file picked in the file dialog.
    func pickedFile(_ url: URL) {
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
                    self.run { $0.pictureChosen() }
                    self.cropping = CroppingPicture(image: image)
                } else {
                    self.run { $0.pictureUnreadable() }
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
                    self.run { $0.pictureUnreadable() }
                    return
                }
                self.run { vm in
                    vm.savePicture(png: bytesOfData(data: png)) { [weak self] in
                        if self?.cropping?.id == picture.id { self?.cropping = nil }
                    }
                }
            }
        }
    }

    deinit { task?.cancel() }
}

/// A picture chosen for the profile picture, oriented.
struct CroppingPicture: Identifiable {
    let id = UUID()
    let image: CGImage
}

/// Settings → Storage for SwiftUI: the shared `StorageViewModel` and its state (this device's offline storage).
@MainActor
final class StorageModel: ObservableObject {
    let vm: StorageViewModel
    @Published private(set) var state: StoragePane
    private var task: Task<Void, Never>?

    init(vm: StorageViewModel) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await _ in vm.state { self?.state = vm.state.value }
        }
    }

    /// Calls `action` on the view model and takes its state at once.
    func run(_ action: (StorageViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    deinit { task?.cancel() }
}

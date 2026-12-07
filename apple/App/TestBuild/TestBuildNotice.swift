#if TEST_BUILD && os(iOS)
import Shared
import SwiftUI
import UIKit

// A test build's notice that a newer test build is uploaded (PLAN.md A12, "Test builds tell when a newer test build is
// uploaded"; for testing only). Compiled only with TT_TEST_BUILD=YES (project.yml); every other build has none of it.

/// Where Update goes: the install link when this build is signed by Siggi's team (so iOS can install the new one over
/// it; Siggi, 2026-12-07: check the team only, not the profile), else the download page.
enum TestBuildLink {
    struct Profile: Equatable {
        let name: String?
        let teams: [String]
    }

    /// The provisioning profile embedded in a development or ad hoc build (none in an App Store or simulator build).
    static var embeddedProfile: Data? {
        Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision").flatMap { try? Data(contentsOf: $0) }
    }

    /// A `.mobileprovision` is a CMS-signed plist: the `<?xml` … `</plist>` part is the plist.
    static func profile(from data: Data) -> Profile? {
        guard let start = data.range(of: Data("<?xml".utf8)),
              let end = data.range(of: Data("</plist>".utf8), in: start.lowerBound..<data.endIndex)
        else { return nil }
        let plist = data.subdata(in: start.lowerBound..<end.upperBound)
        guard let dict = (try? PropertyListSerialization.propertyList(from: plist, options: [], format: nil)) as? [String: Any]
        else { return nil }
        return Profile(name: dict["Name"] as? String, teams: dict["TeamIdentifier"] as? [String] ?? [])
    }

    static func updateURL(profileData: Data?) -> URL {
        let c = TestBuildUpdates.companion
        if let data = profileData, let p = profile(from: data),
           p.teams.contains(c.IOS_TEAM),
           let url = URL(string: c.IOS_INSTALL_URL) {
            return url
        }
        return URL(string: c.PAGE_URL)!
    }
}

/// The device's model code for the test build's report (`iPad13,8`, `iPhone10,3`; the simulated device's in a simulator).
enum TestBuildDevice {
    static var modelCode: String {
        if let simulated = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"], !simulated.isEmpty { // not-ui
            return simulated
        }
        return machine(utsnameMachine())
    }

    /// `utsname.machine`'s bytes up to the first NUL.
    static func machine(_ bytes: [UInt8]) -> String {
        String(decoding: bytes.prefix { $0 != 0 }, as: UTF8.self)
    }

    private static func utsnameMachine() -> [UInt8] {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { Array($0) }
    }
}

/// The shared `TestBuildUpdates` for this app: checks once per launch (Siggi, 2026-12-07; not when the app comes back
/// from the background), and whether to show the notice. Dismissing hides it for this launch.
@MainActor
final class TestBuildNoticeModel: ObservableObject {
    @Published private(set) var available = false
    private let updates: TestBuildUpdates?
    private var observer: Task<Void, Never>?

    init() {
        // This build's number (scripts/set-version.sh); without it there is nothing to compare.
        guard let build = (Bundle.main.object(forInfoDictionaryKey: "TTTestBuild") as? NSNumber)?.int32Value else {
            updates = nil
            return
        }
        // What the check reports (PLAN.md A12, "Test builds report who still uses them"): model code and iOS version,
        // the install id in the device's prefs (AppModel's), the *.siggi.io accounts from the stored server list.
        let support = AppModel.supportDirectory
        let updates = TestBuildUpdates(
            platform: "ios", // not-ui
            appBuild: build,
            url: Self.versionURL,
            model: TestBuildDevice.modelCode,
            osVersion: UIDevice.current.systemVersion,
            prefs: FileKeyValueStore(dir: support.appendingPathComponent("prefs", isDirectory: true).path), // not-ui
            serverListPath: support.appendingPathComponent("servers.json").path // not-ui
        )
        self.updates = updates
        observer = Task { [weak self] in
            for await b in updates.available {
                self?.available = b != nil
            }
        }
        updates.check()
    }

    deinit {
        observer?.cancel()
        updates?.close()
    }

    /// The version file: a debug build's check may point it at a local server (launch argument
    /// `-TTTestBuildVersionURL <url>`); never in a Release build.
    private static var versionURL: String {
        #if DEBUG
        if let url = UserDefaults.standard.string(forKey: "TTTestBuildVersionURL"), !url.isEmpty { return url } // not-ui
        #endif
        return TestBuildUpdates.companion.VERSION_URL
    }

    func update() {
        UIApplication.shared.open(TestBuildLink.updateURL(profileData: TestBuildLink.embeddedProfile))
    }

    func dismiss() {
        updates?.dismiss()
    }
}

/// The notice over the top of the window (both layouts).
struct TestBuildBanner: View {
    @ObservedObject var model: TestBuildNoticeModel

    var body: some View {
        if model.available {
            HStack(spacing: 12) {
                Text("A newer test build is available.")
                    .font(.subheadline)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 4)
                Button("Update") { model.update() }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .accessibilityIdentifier("testBuildUpdate")
                Button { model.dismiss() } label: {
                    Image(systemName: "xmark")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Dismiss")
                .accessibilityIdentifier("testBuildDismiss")
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .shadow(color: .black.opacity(0.15), radius: 8, y: 2)
            .frame(maxWidth: 560)
            .padding(.horizontal, 12)
            .padding(.top, 4)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("testBuildNotice")
            .transition(.move(edge: .top).combined(with: .opacity))
        }
    }
}
#endif

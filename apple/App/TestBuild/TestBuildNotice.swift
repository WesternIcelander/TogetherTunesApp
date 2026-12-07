#if TEST_BUILD && os(iOS)
import Shared
import SwiftUI
import UIKit

// A test build's notice that a newer test build is uploaded (PLAN.md A12, "Test builds tell when a newer test build is
// uploaded"; for testing only). Compiled only with TT_TEST_BUILD=YES (project.yml); every other build has none of it.

/// Where Update goes: the install link when this build is signed with the profile the uploaded IPAs use (so iOS can
/// install the new one over it), else the download page.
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
           p.teams.contains(c.IOS_TEAM), p.name == c.IOS_PROFILE_NAME,
           let url = URL(string: c.IOS_INSTALL_URL) {
            return url
        }
        return URL(string: c.PAGE_URL)!
    }
}

/// The shared `TestBuildUpdates` for this app: checks at start and when the app comes to the foreground (at most once
/// per hour), and whether to show the notice.
@MainActor
final class TestBuildNoticeModel: ObservableObject {
    @Published private(set) var available = false
    private let updates: TestBuildUpdates?
    private var observer: Task<Void, Never>?
    private var foreground: NSObjectProtocol?

    init() {
        // This build's number (scripts/set-version.sh); without it there is nothing to compare.
        guard let build = (Bundle.main.object(forInfoDictionaryKey: "TTTestBuild") as? NSNumber)?.int32Value else {
            updates = nil
            return
        }
        let prefs = FileKeyValueStore(dir: AppModel.supportDirectory.appendingPathComponent("prefs", isDirectory: true).path)
        let updates = TestBuildUpdates(platform: "ios", appBuild: build, prefs: prefs, url: Self.versionURL) // not-ui
        self.updates = updates
        observer = Task { [weak self] in
            for await b in updates.available {
                self?.available = b != nil
            }
        }
        foreground = NotificationCenter.default.addObserver(
            forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main
        ) { [updates] _ in updates.check() }
        updates.check()
    }

    deinit {
        observer?.cancel()
        if let foreground { NotificationCenter.default.removeObserver(foreground) }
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

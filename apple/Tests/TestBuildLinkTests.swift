import Shared
import XCTest
@testable import TogetherTunes

// The test build's Update link (PLAN.md A12, "Test builds tell when a newer test build is uploaded"). Compiled only in
// a test build: `xcodebuild test … TT_TEST_BUILD=YES -only-testing:TogetherTunesTests-iOS/TestBuildLinkTests`.
#if TEST_BUILD && os(iOS)
final class TestBuildLinkTests: XCTestCase {
    private let install = URL(string: "itms-services://?action=download-manifest&url=https://siggi.io/togethertunes/TogetherTunes.plist")!
    private let page = URL(string: "https://siggi.io/togethertunes")!

    /// A made-up profile: a plist between binary bytes, as in a CMS-signed `.mobileprovision`.
    private func profile(name: String, teams: [String]) -> Data {
        let teamXML = teams.map { "<string>\($0)</string>" }.joined()
        let plist = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>AppIDName</key><string>Sample</string>
            <key>Name</key><string>\(name)</string>
            <key>TeamIdentifier</key><array>\(teamXML)</array>
            <key>TeamName</key><string>Sample Team</string>
        </dict>
        </plist>
        """
        var data = Data([0x30, 0x82, 0x4e, 0x1f, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x07, 0x02, 0xa0])
        data.append(Data(plist.utf8))
        data.append(Data([0xa0, 0x82, 0x0f, 0x00, 0x30, 0x82, 0x04, 0x34, 0x00, 0xff]))
        return data
    }

    func testReadsTheProfilesNameAndTeams() {
        let p = TestBuildLink.profile(from: profile(name: "AllApps", teams: ["722346X97C", "ABCDE12345"]))
        XCTAssertEqual(p, TestBuildLink.Profile(name: "AllApps", teams: ["722346X97C", "ABCDE12345"]))
    }

    func testNotAProfileIsNothing() {
        XCTAssertNil(TestBuildLink.profile(from: Data([0x30, 0x82, 0x00, 0x01])))
        XCTAssertNil(TestBuildLink.profile(from: Data("<?xml version=\"1.0\"?><plist><dict>".utf8)))
    }

    func testABuildSignedBySiggisTeamInstallsOverTheAir() {
        XCTAssertEqual(TestBuildLink.updateURL(profileData: profile(name: "AllApps", teams: ["722346X97C"])), install)
        // The team is enough (Siggi, 2026-12-07): any profile of it.
        XCTAssertEqual(TestBuildLink.updateURL(profileData: profile(name: "iOS Team Provisioning Profile: *", teams: ["722346X97C"])), install)
    }

    func testAnyOtherBuildOpensTheDownloadPage() {
        XCTAssertEqual(TestBuildLink.updateURL(profileData: nil), page)
        XCTAssertEqual(TestBuildLink.updateURL(profileData: profile(name: "AllApps", teams: ["ABCDE12345"])), page)
        XCTAssertEqual(TestBuildLink.updateURL(profileData: Data([1, 2, 3])), page)
    }

    func testTheBuildNumberAndCommitAreInTheInfoPlist() {
        let app = Bundle(for: TestBuildNoticeModel.self)
        let build = app.object(forInfoDictionaryKey: "TTTestBuild") as? NSNumber
        XCTAssertNotNil(build)
        XCTAssertGreaterThan(build?.intValue ?? 0, 0)
        let commit = app.object(forInfoDictionaryKey: "TTTestBuildCommit") as? String ?? ""
        XCTAssertNotNil(commit.range(of: "^[0-9a-f]{7}$", options: .regularExpression), commit)
    }

    /// The report's model code (PLAN.md A12, "Test builds report who still uses them").
    func testTheModelCodeIsUtsnamesMachine() {
        XCTAssertEqual(TestBuildDevice.machine(Array("iPad13,8".utf8) + [0, 0, 0x41]), "iPad13,8")
        XCTAssertEqual(TestBuildDevice.machine([]), "")
        // In a simulator: the simulated device's code, never empty or "arm64".
        let code = TestBuildDevice.modelCode
        XCTAssertNotNil(code.range(of: "^(iPhone|iPad|iPod)[0-9]+,[0-9]+$", options: .regularExpression), code)
    }

    /// The shared report as the app makes it: the stored *.siggi.io accounts only.
    func testTheReportReadsTheStoredAccounts() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let path = dir.appendingPathComponent("servers.json").path
        let json = """
        {"servers": [
          {"id": "a", "name": "a", "baseUrl": "https://TT.siggi.io:8443", "accounts": [{"userId": "1", "username": "alice"}]},
          {"id": "b", "name": "b", "baseUrl": "https://music.example.com", "accounts": [{"userId": "2", "username": "bob"}]}
        ]}
        """
        try json.write(toFile: path, atomically: true, encoding: .utf8)
        let accounts = try await TestBuildReport.companion.storedAccounts(serverListPath: path)
        XCTAssertEqual(accounts, ["alice@tt.siggi.io"])
    }
}
#endif

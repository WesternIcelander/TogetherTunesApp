import Shared
import XCTest

/// The shared module's `KeychainTokenStore` in the real app (hosted test): on the iOS simulator only an app has a
/// keychain, so this is where the iOS side is tested (the macOS side also runs in `:shared:macosArm64Test`).
final class KeychainTokenStoreTests: XCTestCase {
    func testStoreReadReplaceAndDelete() async throws {
        let store = KeychainTokenStore()
        XCTAssertEqual(store.kind, .system)
        let server = "test-" + UUID().uuidString
        let other = "test-" + UUID().uuidString
        do {
            let missing = try await store.get(serverId: server, userId: "alice")
            XCTAssertNil(missing)

            try await store.put(serverId: server, userId: "alice", token: "token-one")
            try await store.put(serverId: server, userId: "alice", token: "token-two")
            try await store.put(serverId: server, userId: "bob", token: "token-bob")
            try await store.put(serverId: other, userId: "alice", token: "token-other")
            let replaced = try await store.get(serverId: server, userId: "alice")
            XCTAssertEqual(replaced, "token-two")

            try await store.delete(serverId: server, userId: "alice")
            let deleted = try await store.get(serverId: server, userId: "alice")
            XCTAssertNil(deleted)
            let bob = try await store.get(serverId: server, userId: "bob")
            XCTAssertEqual(bob, "token-bob")

            try await store.deleteServer(serverId: server)
            let bobAfter = try await store.get(serverId: server, userId: "bob")
            XCTAssertNil(bobAfter)
            let untouched = try await store.get(serverId: other, userId: "alice")
            XCTAssertEqual(untouched, "token-other")
        }
        try await store.deleteServer(serverId: server)
        try await store.deleteServer(serverId: other)
    }

    func testCachingStoreFromSwift() async throws {
        let store = CachingTokenStore(delegate: KeychainTokenStore())
        let server = "test-" + UUID().uuidString
        try await store.put(serverId: server, userId: "alice", token: "cached")
        let token = try await store.get(serverId: server, userId: "alice")
        XCTAssertEqual(token, "cached")
        try await store.deleteServer(serverId: server)
        let gone = try await KeychainTokenStore().get(serverId: server, userId: "alice")
        XCTAssertNil(gone)
    }
}

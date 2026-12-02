// Also in the scroll measurement's Release build (TT_TEST_HOOKS, tools/ios-scrollperf.sh only; never in a build
// that ships).
#if DEBUG || TT_TEST_HOOKS
import Foundation
import Shared

/// Debug builds only (and the scroll measurement's TT_TEST_HOOKS build), for an agent driving the simulator or the Mac app: with the launch arguments
/// `-tokenSignIn <baseUrl> <token>` the sign-in screen adds that server and signs in with the token (one the test
/// server handed out), so the frame opens without the browser; `-openLink <path>` then opens that screen (e.g.
/// `/rooms/testroom`, which joins the room). `-addAccount <token>` then signs in a second account on the same server
/// with that token once the first frame shows (the app switches to it). Nothing secret is printed.
enum TokenSignInCheck {
    private static var done = false
    private static var linkOpened = false
    private static var accountAdded = false

    private static func argument(_ name: String, count: Int) -> [String]? {
        let args = ProcessInfo.processInfo.arguments
        guard let index = args.firstIndex(of: name), index + count < args.count else { return nil }
        return Array(args[(index + 1)...(index + count)])
    }

    @MainActor
    static func run(on vm: ServersViewModel) async {
        guard !done, let a = argument("-tokenSignIn", count: 2) else { return }
        done = true
        var added = false
        for await s in vm.state {
            if s.loading { continue }
            if let signIn = s.signIn {
                if !signIn.busy {
                    vm.signInWithToken(token: a[1])
                    return
                }
            } else if !added && !s.adding {
                added = true
                vm.addServer(input: a[0])
            }
        }
    }

    /// `-addAccount <token>`, once, on the first frame: signs in to the server in use with that token.
    @MainActor
    static func addAccount(on vm: ServersViewModel) async {
        guard !accountAdded, let a = argument("-addAccount", count: 1) else { return }
        accountAdded = true
        var opened = false
        for await s in vm.state {
            if s.loading { continue }
            if let signIn = s.signIn {
                if !signIn.busy {
                    vm.signInWithToken(token: a[0])
                    return
                }
            } else if !opened, let server = s.servers.first(where: { $0.inUse }) {
                opened = true
                vm.signIn(serverId: server.id)
            }
        }
    }

    /// `-openLink <path>`, once, on the first frame.
    @MainActor
    static func openLink(on frame: FrameViewModel) {
        guard !linkOpened, let a = argument("-openLink", count: 1) else { return }
        linkOpened = true
        _ = frame.openLink(link: a[0], baseUrl: nil)
    }
}
#endif

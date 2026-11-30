#if DEBUG
import Foundation
import Shared

/// Debug builds only, for an agent driving the simulator or the Mac app: with the launch arguments
/// `-tokenSignIn <baseUrl> <token>` the sign-in screen adds that server and signs in with the token (one the test
/// server handed out), so the frame opens without the browser; `-openLink <path>` then opens that screen (e.g.
/// `/rooms/testroom`, which joins the room). Nothing secret is printed.
enum TokenSignInCheck {
    private static var done = false
    private static var linkOpened = false

    private static func argument(_ name: String, count: Int) -> [String]? {
        let args = ProcessInfo.processInfo.arguments
        guard let index = args.firstIndex(of: name), index + count < args.count else { return nil }
        return Array(args[(index + 1)...(index + count)])
    }

    @MainActor
    static func run(on vm: DebugViewModel) async {
        guard !done, let a = argument("-tokenSignIn", count: 2) else { return }
        done = true
        var added = false
        for await s in vm.state {
            if s is DebugScreen.Servers, !added {
                added = true
                vm.addServer(input: a[0])
            } else if let signIn = s as? DebugScreen.SignIn, !signIn.busy {
                vm.signInWithToken(token: a[1])
                return
            } else if s is DebugScreen.Rooms {
                return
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

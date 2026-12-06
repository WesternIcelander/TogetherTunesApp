import Foundation
import os
import Shared

/// The sync diagnostics (PLAN.md A12 "music cuts out"): the shared engine's `SyncLog` and the AVPlayer's own events
/// go to the unified log, subsystem `io.siggi.togethertunes`, category `sync` (`log stream --predicate
/// 'subsystem == "io.siggi.togethertunes" AND category == "sync"'`, or Console). Lines never carry a URL, a token or
/// a `sig`. The launch argument `-syncLogVerbose` adds a line per sync tick.
enum SyncDiagnostics {
    static let log = Logger(subsystem: "io.siggi.togethertunes", category: "sync")

    /// Connects the shared engine's log (once, at app start).
    static func install() {
        SyncLog.shared.verbose = ProcessInfo.processInfo.arguments.contains("-syncLogVerbose")
        SyncLog.shared.sink = { line in
            log.log("\(line, privacy: .public)")
        }
    }

    /// Logs one line of the Apple player.
    static func player(_ line: @autoclosure () -> String) {
        let text = line()
        log.log("\(text, privacy: .public)")
    }
}

import Foundation

/// Monotonic clock in epoch ms.
enum MonoClock {
    private static let originMs = Date().timeIntervalSince1970 * 1000 - ProcessInfo.processInfo.systemUptime * 1000
    static func now() -> Double { originMs + ProcessInfo.processInfo.systemUptime * 1000 }
}

struct SpikeItem: Equatable {
    let id: String
    let title: String
    let video: Bool
    let file: String
}

struct TimelineSnap: Equatable {
    let state: String
    let entryId: String?
    let anchorServerMs: Double
    let anchorPositionMs: Double
    let item: SpikeItem?

    func position(at serverNowMs: Double) -> Double {
        state == "playing" ? max(0, anchorPositionMs + (serverNowMs - anchorServerMs)) : anchorPositionMs
    }
}

/// Signs in with a password, joins the room over a bare WebSocket, keeps the timeline, and runs a simple clock
/// sync (8 sequential `time` exchanges, lowest RTT, every 15 s, EMA α 0.3). Everything runs on the main actor.
@MainActor
final class RoomFollower {
    let baseUrl: String
    private let username: String
    private let password: String
    private let room: String
    private var token: String?
    private(set) var offsetMs: Double?
    private(set) var rttMs: Double?
    private(set) var timeline: TimelineSnap?
    private var pendingTime: (t0: Double, done: (Double, Double) -> Void)?

    init(baseUrl: String, username: String, password: String, room: String) {
        self.baseUrl = baseUrl
        self.username = username
        self.password = password
        self.room = room
    }

    func serverNow() -> Double { MonoClock.now() + (offsetMs ?? 0) }

    private func login() async throws -> String {
        if let token { return token }
        var req = URLRequest(url: URL(string: baseUrl + "/api/auth/token")!)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["username": username, "password": password])
        let (data, resp) = try await URLSession.shared.data(for: req)
        guard (resp as? HTTPURLResponse)?.statusCode == 201,
              let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tok = obj["token"] as? String else { throw URLError(.userAuthenticationRequired) }
        token = tok
        return tok
    }

    /// A signed URL for the item's file (`POST /api/items/{id}/media-urls`), with the base URL in front.
    func signedUrl(_ item: SpikeItem) async throws -> URL {
        var req = URLRequest(url: URL(string: baseUrl + "/api/items/\(item.id)/media-urls")!)
        req.httpMethod = "POST"
        req.setValue("Bearer \(try await login())", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data("{}".utf8)
        let (data, _) = try await URLSession.shared.data(for: req)
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let files = obj["files"] as? [String: String],
              let path = files[item.file] ?? files["audio.m4a"] else { throw URLError(.badServerResponse) }
        return URL(string: baseUrl + path)!
    }

    func run() async {
        while !Task.isCancelled {
            do { try await session() } catch { spikeLog("EVENT ws-error \(error.localizedDescription)") }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
    }

    private func session() async throws {
        let tok = try await login()
        let wsUrl = URL(string: baseUrl.replacingOccurrences(of: "http", with: "ws", options: .anchored) + "/ws")!
        let task = URLSession.shared.webSocketTask(with: wsUrl)
        task.resume()
        defer { task.cancel(with: .goingAway, reason: nil) }
        func send(_ o: [String: Any]) async throws {
            let data = try JSONSerialization.data(withJSONObject: o)
            try await task.send(.string(String(data: data, encoding: .utf8)!))
        }
        try await send(["type": "auth", "token": tok, "rid": 1])
        try await send(["type": "join", "room": room, "mode": "listen", "rid": 2])
        let clock = Task { @MainActor in
            while !Task.isCancelled {
                var best: (rtt: Double, off: Double)?
                for _ in 0..<8 {
                    let t0 = MonoClock.now()
                    let reply: (Double, Double)? = await withCheckedContinuation { cont in
                        var finished = false
                        pendingTime = (t0, { ts, t1 in
                            if !finished { finished = true; cont.resume(returning: (ts, t1)) }
                        })
                        Task { @MainActor in
                            try? await send(["type": "time", "t0": t0])
                        }
                        DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                            if !finished { finished = true; cont.resume(returning: nil) }
                        }
                    }
                    pendingTime = nil
                    if let (ts, t1) = reply {
                        let rtt = t1 - t0, off = ts - (t0 + t1) / 2
                        if best == nil || rtt < best!.rtt { best = (rtt, off) }
                    }
                }
                if let b = best {
                    if let prev = offsetMs, abs(b.off - prev) <= 1000 { offsetMs = prev + 0.3 * (b.off - prev) } else { offsetMs = b.off }
                    rttMs = b.rtt
                    spikeLog(String(format: "CLOCK offset=%.2f rtt=%.2f sample=%.2f", offsetMs!, b.rtt, b.off))
                }
                try? await Task.sleep(nanoseconds: 15_000_000_000)
            }
        }
        defer { clock.cancel() }
        while true {
            let message = try await task.receive()
            let t1 = MonoClock.now()
            guard case let .string(text) = message,
                  let msg = try JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any] else { continue }
            switch msg["type"] as? String {
            case "time":
                if let t0 = (msg["t0"] as? NSNumber)?.doubleValue, let ts = (msg["ts"] as? NSNumber)?.doubleValue,
                   let p = pendingTime, p.t0 == t0 { p.done(ts, t1) }
            case "ack":
                if (msg["rid"] as? NSNumber)?.intValue == 2 { spikeLog("EVENT joined \(room)") }
            case "error":
                spikeLog("EVENT ws error \(msg["code"] ?? ""): \(msg["message"] ?? "")")
            case "state", "timeline", "queue":
                if msg["timeline"] != nil { apply(msg) }
            default:
                break
            }
        }
    }

    private func apply(_ msg: [String: Any]) {
        guard let t = msg["timeline"] as? [String: Any] else { return }
        var item: SpikeItem?
        if let cur = msg["current"] as? [String: Any], let i = cur["item"] as? [String: Any], let id = i["id"] as? String {
            let video = (i["kind"] as? String) == "video" && (i["presentAsAudio"] as? Bool) != true && i["videoUrl"] != nil
            let url = ((video ? i["videoUrl"] : i["audioUrl"]) as? String) ?? ""
            let file = String(url.split(separator: "/").last ?? "").components(separatedBy: "?")[0]
            item = SpikeItem(id: id, title: i["title"] as? String ?? "", video: video, file: file)
        }
        let snap = TimelineSnap(
            state: t["state"] as? String ?? "idle",
            entryId: t["entryId"] as? String,
            anchorServerMs: (t["anchorServerMs"] as? NSNumber)?.doubleValue ?? 0,
            anchorPositionMs: (t["anchorPositionMs"] as? NSNumber)?.doubleValue ?? 0,
            item: item)
        if snap != timeline {
            spikeLog("EVENT timeline \(snap.state) entry=\(snap.entryId.map { String($0.suffix(8)) } ?? "-") anchor=\(Int64(snap.anchorServerMs))/\(Int64(snap.anchorPositionMs)) item=\(item?.title ?? "-")")
        }
        timeline = snap
    }
}

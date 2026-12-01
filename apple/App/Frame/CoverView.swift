import SwiftUI
import Shared
#if os(iOS)
import UIKit
typealias PlatformImage = UIImage
#else
import AppKit
typealias PlatformImage = NSImage
#endif

/// Loads covers with the account's headers (the bearer header: covers aren't signed URLs) and keeps the recent ones
/// in memory. The URLs and headers are never logged.
@MainActor
final class CoverLoader {
    static let shared = CoverLoader()

    private let cache = NSCache<NSString, PlatformImage>()
    private var loading: [String: Task<PlatformImage?, Never>] = [:]

    init() { cache.countLimit = 300 }

    func cached(_ url: String) -> PlatformImage? { cache.object(forKey: url as NSString) }

    func load(_ url: String, headers: [String: String]) async -> PlatformImage? {
        if let image = cached(url) { return image }
        if let running = loading[url] { return await running.value }
        let task = Task<PlatformImage?, Never> {
            guard let u = URL(string: url) else { return nil }
            var request = URLRequest(url: u)
            for (k, v) in headers { request.setValue(v, forHTTPHeaderField: k) }
            guard let (data, response) = try? await URLSession.shared.data(for: request),
                  (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
            return PlatformImage(data: data)
        }
        loading[url] = task
        let image = await task.value
        loading[url] = nil
        if let image { cache.setObject(image, forKey: url as NSString) }
        return image
    }
}

/// A cover in a `size` square, Siggi's missing-cover picture for `kind` (light or dark by the colour scheme) while
/// there is none or it loads.
struct CoverView: View {
    let url: String?
    let size: CGFloat
    let headers: [String: String]?
    var kind: CoverKind = .music

    @State private var image: PlatformImage?

    var body: some View {
        ZStack {
            if let image {
                #if os(iOS)
                Image(uiImage: image).resizable().scaledToFill()
                #else
                Image(nsImage: image).resizable().scaledToFill()
                #endif
            } else {
                MissingCoverImage(kind: kind)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: 4))
        .accessibilityHidden(true)
        .task(id: TaskKey(url: url, ready: headers != nil)) {
            guard let url, let headers else {
                image = nil
                return
            }
            image = CoverLoader.shared.cached(url)
            if image == nil { image = await CoverLoader.shared.load(url, headers: headers) }
        }
    }

    private struct TaskKey: Equatable {
        let url: String?
        let ready: Bool
    }
}

import SwiftUI
import Shared
import ImageIO
#if os(iOS)
import UIKit
typealias PlatformImage = UIImage
#else
import AppKit
typealias PlatformImage = NSImage
#endif

/// Loads covers with the account's headers (the bearer header: covers aren't signed URLs) and keeps the recent ones
/// in memory. The URLs and headers are never logged.
///
/// Images are decoded off the main thread, and covers for a drawn size are downsampled to it (`pixels`, the longer
/// side of the drawn square in pixels): a full-size cover decoded lazily on the main thread when a row scrolled in
/// made the lists stutter (PLAN.md A12, iOS scrolling performance). The downloaded bytes are kept apart (fewer, as
/// they are larger) so another size of the same cover doesn't download it again.
@MainActor
final class CoverLoader {
    static let shared = CoverLoader()

    private let cache = NSCache<NSString, PlatformImage>()
    private let bytes = NSCache<NSString, NSData>()
    private var loading: [String: Task<PlatformImage?, Never>] = [:]
    private var fetching: [String: Task<Data?, Never>] = [:]

    init() {
        cache.countLimit = 400
        bytes.countLimit = 120
        bytes.totalCostLimit = 24 << 20
    }

    private static func key(_ url: String, _ pixels: Int?) -> String { pixels.map { "\($0)|" + url } ?? url }

    /// The image of `url` decoded at `pixels` (nil: its full size), if it is in memory.
    func cached(_ url: String, pixels: Int? = nil) -> PlatformImage? { cache.object(forKey: Self.key(url, pixels) as NSString) }

    func load(_ url: String, headers: [String: String], pixels: Int? = nil) async -> PlatformImage? {
        let key = Self.key(url, pixels)
        if let image = cache.object(forKey: key as NSString) { return image }
        if let running = loading[key] { return await running.value }
        let task = Task<PlatformImage?, Never> {
            guard let data = await self.data(url, headers: headers) else { return nil }
            return await Task.detached(priority: .userInitiated) { Self.decode(data, maxPixels: pixels) }.value
        }
        loading[key] = task
        let image = await task.value
        loading[key] = nil
        if let image { cache.setObject(image, forKey: key as NSString) }
        return image
    }

    private func data(_ url: String, headers: [String: String]) async -> Data? {
        if let d = bytes.object(forKey: url as NSString) { return d as Data }
        if let running = fetching[url] { return await running.value }
        let task = Task<Data?, Never> {
            guard let u = URL(string: url) else { return nil }
            var request = URLRequest(url: u)
            for (k, v) in headers { request.setValue(v, forHTTPHeaderField: k) }
            guard let (data, response) = try? await URLSession.shared.data(for: request),
                  (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
            return data
        }
        fetching[url] = task
        let data = await task.value
        fetching[url] = nil
        if let data { bytes.setObject(data as NSData, forKey: url as NSString, cost: data.count) }
        return data
    }

    /// Decodes `data` now (not lazily when it is first drawn), so that the shorter side covers `maxPixels` (a cover
    /// fills its square) but no larger; nil: at its full size.
    nonisolated static func decode(_ data: Data, maxPixels: Int?) -> PlatformImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = (props[kCGImagePropertyPixelWidth] as? NSNumber)?.doubleValue,
              let h = (props[kCGImagePropertyPixelHeight] as? NSNumber)?.doubleValue, w > 0, h > 0 else { return nil }
        let longer = max(w, h)
        var limit = longer
        if let maxPixels { limit = min(longer, Double(maxPixels) * longer / min(w, h)) }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: Int(limit.rounded(.up)),
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        #if os(iOS)
        return UIImage(cgImage: cg)
        #else
        return NSImage(cgImage: cg, size: NSSize(width: cg.width, height: cg.height))
        #endif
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
    @Environment(\.displayScale) private var scale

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
        .task(id: TaskKey(url: url, ready: headers != nil, pixels: pixels)) {
            guard let url, let headers else {
                image = nil
                return
            }
            image = CoverLoader.shared.cached(url, pixels: pixels)
            if image == nil { image = await CoverLoader.shared.load(url, headers: headers, pixels: pixels) }
        }
    }

    /// The drawn size in pixels, rounded up to 16 so that nearby sizes (a growing Now Playing cover) share images.
    private var pixels: Int { (Int((size * scale).rounded(.up)) + 15) / 16 * 16 }

    private struct TaskKey: Equatable {
        let url: String?
        let ready: Bool
        let pixels: Int
    }
}

import AVFoundation
import Foundation
import Shared
#if canImport(UniformTypeIdentifiers)
import UniformTypeIdentifiers
#endif

/// Play while downloading on Apple (PLAN.md A10): AVPlayer reads a `MediaSource.Cached` file through the shared range
/// reader (`MediaReader`) instead of streaming it, so whatever plays is stored at the same time and no byte is fetched
/// twice. The asset gets a URL of a scheme of its own (`ttcache://`), which AVFoundation can't open itself, so it asks
/// this `AVAssetResourceLoaderDelegate`:
///
/// - **Content information:** the file's real length and type come from the server's answer (`MediaReader.length()`
///   waits for the first one when nothing of the file is here yet; `contentType` is its `Content-Type`), with byte
///   ranges supported.
/// - **Data requests:** each has a reader of its own (opened for it, closed when it ends), answered as the bytes
///   arrive (each read hands over what is here, at least one byte), so a request for bytes not here yet waits like a
///   slow stream while they go to the front of the download. The newest request leads the download: AVPlayer asks for
///   a seek's bytes in a new request while an older one to the end of the file stays open and keeps reading from the
///   start; on one shared reader that older one led, and the seek waited until the file had been filled up to it
///   (PLAN.md A12). The loader's own reader (content information) holds the file meanwhile.
/// - **Cancellation:** `didCancel` (a seek away, a new item, an unload) cancels the request's task, which cancels its
///   waiting read and its urgency in shared. `close()` lets the file go once the asset is replaced.
/// - **Errors:** a failed read (offline, a timeout, the download failed for good) finishes the request with an error,
///   which AVPlayer reports as the item's failure (a network error for the shared error handling).
///
/// The order of the download, the stores and the counting stay in shared; this is only the adapter.
final class CachedResourceLoader: NSObject, AVAssetResourceLoaderDelegate {
    static let scheme = "ttcache"

    /// The largest piece read at once; AVPlayer gets each piece as soon as it is here.
    private static let pieceBytes: Int32 = 256 * 1024

    let source: MediaSource.Cached
    /// The resource loader's callbacks come here (AVFoundation's own queue would block the player).
    let queue = DispatchQueue(label: "io.siggi.togethertunes.cached-loader")

    private let lock = NSLock()
    private var reader: MediaReader?
    private var opening: Task<MediaReader, Error>?
    private var tasks: [ObjectIdentifier: Task<Void, Never>] = [:]
    private var closed = false

    init(source: MediaSource.Cached) {
        self.source = source
    }

    /// The URL to give `AVURLAsset` (with this loader as its resource loader's delegate).
    var url: URL {
        let ref = source.ref
        return URL(string: "\(Self.scheme)://\(ref.itemId)/v\(ref.mediaVersion)/\(ref.fileName)")!
    }

    /// Makes an asset that reads through this loader.
    func makeAsset() -> AVURLAsset {
        let asset = AVURLAsset(url: url)
        asset.resourceLoader.setDelegate(self, queue: queue)
        return asset
    }

    /// Ends every pending request and lets the file go (the download goes on in background order).
    func close() {
        lock.lock()
        closed = true
        let pending = Array(tasks.values)
        tasks = [:]
        let r = reader
        reader = nil
        let o = opening
        opening = nil
        lock.unlock()
        for t in pending { t.cancel() }
        o?.cancel()
        if let r { r.close() }
        else if let o { Task { if let r = try? await o.value { r.close() } } }
    }

    // MARK: AVAssetResourceLoaderDelegate

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        guard loadingRequest.request.url?.scheme == Self.scheme else { return false }
        let key = ObjectIdentifier(loadingRequest)
        lock.lock()
        if closed {
            lock.unlock()
            return false
        }
        let task = Task { [weak self] in
            guard let self else { return }
            await self.serve(loadingRequest)
            self.lock.lock()
            self.tasks[key] = nil
            self.lock.unlock()
        }
        tasks[key] = task
        lock.unlock()
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        lock.lock()
        let task = tasks.removeValue(forKey: ObjectIdentifier(loadingRequest))
        lock.unlock()
        task?.cancel()
    }

    // MARK: Serving

    private func openReader() async throws -> MediaReader {
        lock.lock()
        if let r = reader {
            lock.unlock()
            return r
        }
        let task: Task<MediaReader, Error>
        if let o = opening {
            task = o
        } else {
            let source = self.source
            task = Task { try await source.open() }
            opening = task
        }
        lock.unlock()
        let r = try await task.value
        lock.lock()
        if closed {
            lock.unlock()
            r.close()
            throw CancellationError()
        }
        if reader == nil { reader = r }
        opening = nil
        lock.unlock()
        return r
    }

    private func serve(_ request: AVAssetResourceLoadingRequest) async {
        do {
            let reader = try await openReader()
            let length = try await reader.length().int64Value
            if let info = request.contentInformationRequest {
                info.contentType = Self.uti(of: reader.contentType, fileName: source.fileName)
                info.contentLength = length
                info.isByteRangeAccessSupported = true
            }
            if let data = request.dataRequest {
                // Its own reader, so the download follows the newest request (see above).
                let own = try await source.open()
                defer { own.close() }
                let reader = own
                var offset = data.currentOffset
                let end: Int64 = data.requestsAllDataToEndOfResource ? length : min(length, data.requestedOffset + Int64(data.requestedLength))
                while offset < end {
                    try Task.checkCancellation()
                    let want = Int32(min(Int64(Self.pieceBytes), end - offset))
                    guard let piece = try await AppleMediaReads.shared.read(reader: reader, offset: offset, maxCount: want) else { break }
                    try Task.checkCancellation()
                    data.respond(with: piece)
                    offset += Int64(piece.count)
                }
            }
            if !Task.isCancelled { request.finishLoading() }
        } catch {
            let kotlin = (error as NSError).userInfo["KotlinException"]
            if Task.isCancelled || error is CancellationError || kotlin is MediaReadCancelledException { return }
            request.finishLoading(with: NSError(domain: NSURLErrorDomain, code: NSURLErrorNetworkConnectionLost, userInfo: [NSLocalizedDescriptionKey: "The media couldn't be read"]))
        }
    }

    /// The uniform type of a file of MIME type [mime] (the server's `Content-Type`), by its name when unknown.
    static func uti(of mime: String, fileName: String) -> String {
        let base = mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
        switch base {
        case "audio/mp4", "audio/x-m4a", "audio/m4a": return AVFileType.m4a.rawValue
        case "video/mp4": return AVFileType.mp4.rawValue
        case "video/quicktime": return AVFileType.mov.rawValue
        case "audio/mpeg": return AVFileType.mp3.rawValue
        default: break
        }
        if #available(iOS 14.0, macOS 11.0, *) {
            if let t = UTType(mimeType: base) { return t.identifier }
            if let t = UTType(filenameExtension: (fileName as NSString).pathExtension) { return t.identifier }
        }
        return fileName.hasSuffix(".mp4") ? AVFileType.mp4.rawValue : AVFileType.m4a.rawValue
    }
}

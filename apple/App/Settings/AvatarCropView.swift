import ImageIO
import Shared
import SwiftUI
import UniformTypeIdentifiers

// The profile picture's crop (the web's avatarui.ts crop modal, ui.md#profile-pictures): the whole picture scaled to
// fit, a square on it (drag inside to move, drag a corner to resize; arrows / Shift+arrows with a keyboard; VoiceOver's
// adjust resizes it), the outside dimmed, and a live circular preview. Save uploads the square (at most 512 px) as
// PNG. The maths is the shared AvatarCrop's.

/// Decoding a chosen picture and encoding the cropped square (ImageIO).
enum PictureCodec {
    /// The picture in `data` with its EXIF orientation applied, or nil when it isn't a picture.
    static func decode(_ data: Data) -> CGImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil), CGImageSourceGetCount(source) > 0,
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int, let h = props[kCGImagePropertyPixelHeight] as? Int,
              w > 0, h > 0
        else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: max(w, h),
            kCGImageSourceShouldCacheImmediately: true,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }

    /// `crop` of `image` scaled to `AvatarCrop.uploadSize` (at most 512 px square), as PNG.
    static func png(_ image: CGImage, crop: Crop) -> Data? {
        let c = AvatarCrop.shared.clampCrop(c: crop, iw: Int32(image.width), ih: Int32(image.height))
        guard let part = image.cropping(to: CGRect(x: Int(c.x), y: Int(c.y), width: Int(c.size), height: Int(c.size))) else { return nil }
        let out = Int(AvatarCrop.shared.uploadSize(c: c))
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let ctx = CGContext(data: nil, width: out, height: out, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        ctx.interpolationQuality = .high
        ctx.draw(part, in: CGRect(x: 0, y: 0, width: out, height: out))
        guard let scaled = ctx.makeImage() else { return nil }
        let data = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, scaled, nil)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return data as Data
    }
}

/// The crop sheet for `picture`; `error` is a failed upload's message (the sheet stays open).
struct AvatarCropSheet: View {
    let picture: CroppingPicture
    let error: String?
    let busy: Bool
    let onCancel: () -> Void
    let onSave: (Crop) -> Void
    @State private var crop: Crop
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif

    init(picture: CroppingPicture, error: String?, busy: Bool, onCancel: @escaping () -> Void, onSave: @escaping (Crop) -> Void) {
        self.picture = picture
        self.error = error
        self.busy = busy
        self.onCancel = onCancel
        self.onSave = onSave
        _crop = State(initialValue: AvatarCrop.shared.initialCrop(iw: Int32(picture.image.width), ih: Int32(picture.image.height)))
    }

    var body: some View {
        DialogContainer(
            title: SR.PROFILE_PICTURE,
            okLabel: SR.SAVE,
            okEnabled: !busy,
            okId: "crop.save",
            cancelId: "crop.cancel",
            onOK: {
                onSave(AvatarCrop.shared.clampCrop(c: crop, iw: Int32(picture.image.width), ih: Int32(picture.image.height)))
            },
            onCancel: onCancel
        ) {
            VStack(alignment: .leading, spacing: 12) {
                Text(SR.CROP_HINT).font(.callout).foregroundColor(.secondary)
                if stacked {
                    VStack(spacing: 16) {
                        CropStageView(image: picture.image, crop: $crop, box: stageBox)
                        preview
                    }
                    .frame(maxWidth: .infinity)
                } else {
                    HStack(alignment: .top, spacing: 16) {
                        CropStageView(image: picture.image, crop: $crop, box: stageBox)
                        preview
                    }
                }
                if busy { ProgressView().accessibilityIdentifier("crop.busy") }
                if let error {
                    Text(error).foregroundColor(.red).accessibilityIdentifier("crop.error")
                }
                Spacer(minLength: 0)
            }
            .padding(20)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("crop.dialog")
        }
        .interactiveDismissDisabled(busy)
    }

    /// The preview under the picture on narrow screens, beside it otherwise.
    private var stacked: Bool {
        #if os(iOS)
        return sizeClass == .compact
        #else
        return false
        #endif
    }

    /// The largest the shown picture gets (it is scaled to fit this square).
    private var stageBox: CGFloat {
        #if os(iOS)
        return min(360, UIScreen.main.bounds.width - 64)
        #else
        return 360
        #endif
    }

    private var preview: some View {
        VStack(spacing: 4) {
            CirclePreview(image: picture.image, crop: crop)
            Text(SR.PREVIEW).font(.caption).foregroundColor(.secondary)
        }
    }
}

/// The picture scaled to fit with the square on it.
private struct CropStageView: View {
    let image: CGImage
    @Binding var crop: Crop
    let box: CGFloat
    /// What the drag in progress grabbed (nil: nothing yet, or it missed the square).
    @State private var grab: CropGrab?
    @State private var dragging = false
    @State private var start: Crop?

    private let pad: CGFloat = 12
    private var iw: Int32 { Int32(image.width) }
    private var ih: Int32 { Int32(image.height) }

    var body: some View {
        let scale = AvatarCrop.shared.fitScale(iw: iw, ih: ih, boxW: Double(box), boxH: Double(box))
        let w = CGFloat(Double(iw) * scale)
        let h = CGFloat(Double(ih) * scale)
        let left = CGFloat(Double(crop.x) * scale)
        let top = CGFloat(Double(crop.y) * scale)
        let size = CGFloat(Double(crop.size) * scale)
        let stage = ZStack(alignment: .topLeading) {
            Image(decorative: image, scale: 1)
                .resizable()
                .interpolation(.medium)
                .frame(width: w, height: h)
            // The outside dimmed.
            Path { p in
                p.addRect(CGRect(x: 0, y: 0, width: w, height: h))
                p.addRect(CGRect(x: left, y: top, width: size, height: size))
            }
            .fill(Color.black.opacity(0.5), style: FillStyle(eoFill: true))
            Rectangle()
                .stroke(Color.white, lineWidth: 2)
                .frame(width: size, height: size)
                .offset(x: left, y: top)
            ForEach(0..<4) { i in
                Rectangle()
                    .fill(Color.white)
                    .frame(width: 10, height: 10)
                    .offset(x: left + (i % 2 == 0 ? 0 : size) - 5, y: top + (i < 2 ? 0 : size) - 5)
            }
        }
        .frame(width: w, height: h, alignment: .topLeading)
        .padding(pad)
        .contentShape(Rectangle())
        .gesture(drag(scale))
        .accessibilityElement()
        .accessibilityLabel(SR.CROP_HINT)
        .accessibilityValue(AvatarCrop.shared.cropText(c: crop, iw: iw, ih: ih))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: key(.right, shift: true)
            case .decrement: key(.left, shift: true)
            @unknown default: break
            }
        }
        .accessibilityIdentifier("crop.stage")
        #if os(macOS)
        return stage
            .focusable()
            .onMoveCommand { direction in
                let shift = NSEvent.modifierFlags.contains(.shift)
                switch direction {
                case .left: key(.left, shift: shift)
                case .right: key(.right, shift: shift)
                case .up: key(.up, shift: shift)
                case .down: key(.down, shift: shift)
                @unknown default: break
                }
            }
        #else
        return KeyboardCrop(content: stage) { k, shift in key(k, shift: shift) }
        #endif
    }

    private func key(_ k: CropKey, shift: Bool) {
        crop = AvatarCrop.shared.keyCrop(c: crop, key: k, shift: shift, iw: iw, ih: ih)
    }

    /// A drag inside the square moves it, a drag from a corner resizes it.
    private func drag(_ scale: Double) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { v in
                if !dragging {
                    dragging = true
                    #if os(iOS)
                    let reach = AvatarCrop.shared.GRAB_TOUCH
                    #else
                    let reach = AvatarCrop.shared.GRAB_MOUSE
                    #endif
                    grab = AvatarCrop.shared.hitTest(
                        c: crop, scale: scale, px: Double(v.startLocation.x - pad), py: Double(v.startLocation.y - pad), grab: reach
                    )
                    start = crop
                }
                guard let grab, let start else { return }
                let sx = Double(v.translation.width) / scale
                let sy = Double(v.translation.height) / scale
                switch onEnum(of: grab) {
                case .move:
                    crop = AvatarCrop.shared.moveCrop(start: start, dx: sx, dy: sy, iw: iw, ih: ih)
                case .corner(let c):
                    crop = AvatarCrop.shared.resizeCorner(start: start, corner: c.corner, dx: sx, dy: sy, iw: iw, ih: ih)
                }
            }
            .onEnded { _ in
                dragging = false
                grab = nil
                start = nil
            }
    }
}

#if os(iOS)
/// Arrows and Shift+arrows on the square with a hardware keyboard (iPad, iOS 17+).
private struct KeyboardCrop<Content: View>: View {
    let content: Content
    let onKey: (CropKey, Bool) -> Void

    var body: some View {
        if #available(iOS 17, *) {
            content
                .focusable()
                .onKeyPress(keys: [.leftArrow, .rightArrow, .upArrow, .downArrow], phases: [.down, .repeat]) { press in
                    let k: CropKey
                    switch press.key {
                    case .leftArrow: k = .left
                    case .rightArrow: k = .right
                    case .upArrow: k = .up
                    default: k = .down
                    }
                    onKey(k, press.modifiers.contains(.shift))
                    return .handled
                }
        } else {
            content
        }
    }
}
#endif

/// The chosen square as it will show: in a circle.
private struct CirclePreview: View {
    let image: CGImage
    let crop: Crop

    var body: some View {
        Group {
            if let part = image.cropping(to: CGRect(x: Int(crop.x), y: Int(crop.y), width: Int(crop.size), height: Int(crop.size))) {
                Image(decorative: part, scale: 1).resizable().interpolation(.medium)
            } else {
                Color.gray
            }
        }
        .frame(width: 96, height: 96)
        .clipShape(Circle())
        .accessibilityIdentifier("crop.preview")
    }
}

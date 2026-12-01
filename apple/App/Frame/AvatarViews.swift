import Shared
import SwiftUI

// Profile pictures (ui.md#profile-pictures): the picture in a circle, or the letter avatar on the user's colour
// (`avatar.ts avatarPlaceholder`, `AvatarPalette`), following light and dark mode. Used by the people lists, the
// account button, the Account tab and the settings' Account tab.

/// A picture in a circle (loaded with the account's headers), or `letter` on its colour; a grey circle for a deleted
/// account (and while a picture loads).
struct AvatarCircleView: View {
    let url: String?
    let letter: String
    let colour: Int
    var deleted = false
    let size: CGFloat
    let headers: [String: String]?
    let id: String
    @Environment(\.colorScheme) private var scheme
    @State private var image: PlatformImage?

    var body: some View {
        let dark = scheme == .dark
        ZStack {
            if let image {
                #if os(iOS)
                Image(uiImage: image).resizable().scaledToFill()
                #else
                Image(nsImage: image).resizable().scaledToFill()
                #endif
            } else {
                Circle().fill(Color(hex: avatarFill(url: url, colour: colour, deleted: deleted, dark: dark)))
                if !deleted && url == nil {
                    Text(letter)
                        .font(.system(size: size * 0.45, weight: .semibold))
                        .foregroundColor(Color(hex: avatarLetterColour(dark: dark)))
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
        .accessibilityHidden(true)
        .accessibilityIdentifier(id)
        .task(id: AvatarKey(url: url, ready: headers != nil)) {
            image = await loadAvatar(url, headers: headers)
        }
    }
}

/// The signed-in user's own picture or letter (`FrameUser` / the settings' `AccountPane`).
struct UserAvatarView: View {
    let url: String?
    let letter: String
    let colour: Int32
    let size: CGFloat
    let headers: [String: String]?
    let id: String

    var body: some View {
        AvatarCircleView(url: url, letter: letter, colour: Int(colour), size: size, headers: headers, id: id + (url != nil ? ".picture" : ".letter"))
    }
}

/// The circle's colour: the user's (letter avatars), grey for deleted accounts and behind a picture.
func avatarFill(url: String?, colour: Int, deleted: Bool, dark: Bool) -> String {
    let palette = AvatarPalette.shared
    if deleted || url != nil { return dark ? palette.DELETED_DARK : palette.DELETED_LIGHT }
    let colours = dark ? palette.dark : palette.light
    return colours[((colour % colours.count) + colours.count) % colours.count]
}

func avatarLetterColour(dark: Bool) -> String { dark ? AvatarPalette.shared.LETTER_DARK : AvatarPalette.shared.LETTER_LIGHT }

/// The picture at `url` (nil without one, or until the headers are known).
@MainActor
func loadAvatar(_ url: String?, headers: [String: String]?) async -> PlatformImage? {
    guard let url, let headers else { return nil }
    if let cached = CoverLoader.shared.cached(url) { return cached }
    return await CoverLoader.shared.load(url, headers: headers)
}

private struct AvatarKey: Equatable {
    let url: String?
    let ready: Bool
}

/// The avatar drawn into an image, for places that only take an image (the toolbar's account menu): the picture in a
/// circle, or the letter on its colour.
func avatarImage(picture: PlatformImage?, letter: String, fill: String, letterColour: String, size: CGFloat) -> PlatformImage {
    let rect = CGRect(x: 0, y: 0, width: size, height: size)
    let font = PlatformFont.systemFont(ofSize: size * 0.45, weight: .semibold)
    let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: PlatformColor(Color(hex: letterColour))]
    let text = NSAttributedString(string: letter, attributes: attrs)
    func draw() {
        if let picture {
            let w = picture.size.width, h = picture.size.height
            let s = max(size / max(w, 1), size / max(h, 1))
            let r = CGRect(x: (size - w * s) / 2, y: (size - h * s) / 2, width: w * s, height: h * s)
            picture.draw(in: r)
        } else {
            PlatformColor(Color(hex: fill)).setFill()
            PlatformBezierPath(rect: rect).fill()
            let t = text.size()
            text.draw(at: CGPoint(x: (size - t.width) / 2, y: (size - t.height) / 2))
        }
    }
    #if os(iOS)
    let format = UIGraphicsImageRendererFormat.preferred()
    format.opaque = false
    return UIGraphicsImageRenderer(size: rect.size, format: format).image { _ in
        UIBezierPath(ovalIn: rect).addClip()
        draw()
    }.withRenderingMode(.alwaysOriginal)
    #else
    return NSImage(size: rect.size, flipped: true) { _ in
        NSBezierPath(ovalIn: rect).addClip()
        draw()
        return true
    }
    #endif
}

#if os(iOS)
typealias PlatformFont = UIFont
typealias PlatformColor = UIColor
typealias PlatformBezierPath = UIBezierPath
#else
typealias PlatformFont = NSFont
typealias PlatformColor = NSColor
typealias PlatformBezierPath = NSBezierPath
#endif

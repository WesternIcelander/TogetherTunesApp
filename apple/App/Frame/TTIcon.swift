import SwiftUI
import Shared

/// Siggi's icon `name` (../web/static/img/icons, copied by tools/sync-graphics.sh into the asset catalog as an SVG
/// rendered as a template) in a `size` square. It is drawn in the foreground style around it (the text colour, a
/// button's tint, `.foregroundColor`), never the SVG's black, so it follows light and dark mode at once. Play, pause
/// and stop fill only about 100 of their 256 inside their circle; beside other icons they are drawn
/// `TTIcon.playSize(neighbour)` large. The image is decorative: the button around it carries the label. It grows with
/// Dynamic Type (at most 1.5 times).
struct TTIcon: View {
    let name: IconName
    var size: CGFloat = 20
    /// Dynamic Type: the icons grow with the text, up to 1.5 times (the bars and rows around them keep their layout).
    @ScaledMetric(relativeTo: .body) private var scale: CGFloat = 1

    init(_ name: IconName, size: CGFloat = 20) {
        self.name = name
        self.size = size
    }

    var body: some View {
        Image(decorative: name.asset)
            .renderingMode(.template)
            .resizable()
            .interpolation(.high)
            .scaledToFit()
            .frame(width: size * min(scale, 1.5), height: size * min(scale, 1.5))
    }

    /// The play / pause / stop icon's size beside icons of `neighbour` size (2.56 times, as on the web).
    static func playSize(_ neighbour: CGFloat) -> CGFloat { neighbour * CGFloat(IconsKt.PLAY_ICON_SCALE) }

    static func heart(_ liked: Bool) -> IconName { IconsKt.heartIcon(liked: liked) }
    static func play(_ playing: Bool) -> IconName { IconsKt.playIcon(playing: playing) }
    static func speaker(_ muted: Bool) -> IconName { IconsKt.speakerIcon(muted: muted) }
    static func autoplay(_ on: Bool) -> IconName { IconsKt.autoplayIcon(on: on) }
}

/// The missing-cover picture for `kind` (the asset catalog's light and dark appearances), filling its frame. It picks
/// the appearance of the colour scheme around it, so it switches with the system's mode or the app's Appearance.
struct MissingCoverImage: View {
    let kind: CoverKind

    var body: some View {
        Image(decorative: kind.asset)
            .resizable()
            .scaledToFill()
            .accessibilityIdentifier("cover.none." + kind.file)
    }
}

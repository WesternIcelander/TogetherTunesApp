import Shared
import SwiftUI

/// The user's accent colour, heart colours and logo (`AppViewModel.appearance`; ../plan/docs/api.md
/// #user-preference-colours) in the colour scheme shown. A custom accent replaces the system's tint (`.tint` and
/// `Color.accentColor`); the default keeps it. Everything follows the scheme around (the system, the Appearance
/// setting, the Now Playing View's dark bar) and switches with it at once.
struct TTColours {
    /// The custom accent; nil keeps the system's.
    let customAccent: Color?
    let heartLiked: Color
    let heartUnliked: Color
    /// The flat logo in the accent instead of the colour logo.
    let flatLogo: Bool

    /// The accent shown.
    var accent: Color { customAccent ?? .accentColor }

    /// A heart's colour.
    func heart(_ liked: Bool) -> Color { liked ? heartLiked : heartUnliked }

    /// A song title in a list: the accent for the song playing for this user (`PlayingSong.marks`), else the text colour.
    func songTitle(_ playing: PlayingSong?, item: String, entry: String? = nil, text: Color = .primary) -> Color {
        (playing?.marks(rowItemId: item, rowEntryId: entry) ?? false) ? accent : text
    }

    init(_ prefs: AppearancePrefs, dark: Bool) {
        let c = prefs.colours(dark: dark)
        customAccent = c.customAccent ? c.accent.rgb.map(Color.init(rgb:)) : nil
        let accent = customAccent ?? .accentColor
        func colour(_ t: ThemeColour) -> Color {
            switch t.role {
            case .text: return .primary
            case .platformAccent: return accent
            case .rgb: return t.rgb.map(Color.init(rgb:)) ?? .primary
            }
        }
        heartLiked = colour(c.heartLiked)
        heartUnliked = colour(c.heartUnliked)
        flatLogo = c.flatLogo
    }

    static let defaults = TTColours(AppearancePrefs.companion.DEFAULT, dark: false)
}

extension Color {
    /// An sRGB colour of the shared module.
    init(rgb: Rgb) {
        self.init(.sRGB, red: Double(rgb.r) / 255, green: Double(rgb.g) / 255, blue: Double(rgb.b) / 255, opacity: 1)
    }
}

private struct AppearanceKey: EnvironmentKey {
    static let defaultValue = AppearancePrefs.companion.DEFAULT
}

private struct TTColoursKey: EnvironmentKey {
    static let defaultValue = TTColours.defaults
}

extension EnvironmentValues {
    /// The user's appearance preferences (set at the root).
    var ttAppearance: AppearancePrefs {
        get { self[AppearanceKey.self] }
        set { self[AppearanceKey.self] = newValue }
    }

    /// The appearance in the scheme shown (`ttAppearance()` sets it).
    var ttColours: TTColours {
        get { self[TTColoursKey.self] }
        set { self[TTColoursKey.self] = newValue }
    }
}

/// Applies `ttAppearance` for the colour scheme around: the accent as the tint and `Color.accentColor`, and `ttColours`.
private struct AppearanceModifier: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.ttAppearance) private var prefs

    func body(content: Content) -> some View {
        let colours = TTColours(prefs, dark: scheme == .dark)
        content
            .tint(colours.customAccent)
            .accentColor(colours.customAccent)
            .environment(\.ttColours, colours)
    }
}

extension View {
    /// The user's appearance for the colour scheme around this view. Apply it again inside a part that forces its own
    /// scheme, before the `.environment(\.colorScheme, …)` that forces it.
    func ttAppearance() -> some View { modifier(AppearanceModifier()) }
}

/// The TogetherTunes logo in a `size` square, by the Logo preference: the colour logo (never tinted), or the flat logo
/// drawn in the accent. Decorative. The app icon itself never changes.
struct TTLogo: View {
    var size: CGFloat = 24
    @Environment(\.ttColours) private var colours

    var body: some View {
        if colours.flatLogo {
            Image(decorative: "logo_flat")
                .renderingMode(.template)
                .resizable()
                .interpolation(.high)
                .scaledToFit()
                .foregroundColor(colours.accent)
                .frame(width: size, height: size)
                .accessibilityIdentifier("logo.flat")
        } else {
            Image(decorative: "logo_colour")
                .renderingMode(.original)
                .resizable()
                .interpolation(.high)
                .scaledToFit()
                .frame(width: size, height: size)
                .accessibilityIdentifier("logo.colour")
        }
    }
}

/// Siggi's heart (filled when liked) in the liked or the empty heart's colour.
struct TTHeart: View {
    let liked: Bool
    var size: CGFloat = 20
    @Environment(\.ttColours) private var colours

    var body: some View {
        TTIcon(TTIcon.heart(liked), size: size).foregroundColor(colours.heart(liked))
    }
}

/// The Appearance preference applied to the app's windows (iOS: every window's interface style, which reaches sheets
/// and menus too; macOS: the app's appearance, which reaches every window and the Settings window). Match System
/// lets the system's setting through again.
@MainActor
func applyTheme(_ theme: ThemePref) {
    #if os(iOS)
    let style: UIUserInterfaceStyle
    switch theme {
    case .light: style = .light
    case .dark: style = .dark
    default: style = .unspecified
    }
    for scene in UIApplication.shared.connectedScenes {
        guard let windows = (scene as? UIWindowScene)?.windows else { continue }
        for w in windows where w.overrideUserInterfaceStyle != style { w.overrideUserInterfaceStyle = style }
    }
    #else
    let appearance: NSAppearance?
    switch theme {
    case .light: appearance = NSAppearance(named: .aqua)
    case .dark: appearance = NSAppearance(named: .darkAqua)
    default: appearance = nil
    }
    if NSApp.appearance?.name != appearance?.name { NSApp.appearance = appearance }
    #endif
}

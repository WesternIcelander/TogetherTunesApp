import SwiftUI
#if os(macOS)
import AppKit
#else
import UIKit
#endif

/// The system's Reduce Motion setting (iOS / iPadOS: Accessibility > Motion; macOS: Accessibility > Display).
var systemReducesMotion: Bool {
    #if os(macOS)
    NSWorkspace.shared.accessibilityDisplayShouldReduceMotion
    #else
    UIAccessibility.isReduceMotionEnabled
    #endif
}

/// `withAnimation`, without the movement when the system asks for reduced motion (the change then happens at once).
/// Fades (the Now Playing View's bar) stay: Reduce Motion is about movement, and a dissolve is what it asks for.
func withMotion(_ body: () -> Void) {
    withAnimation(systemReducesMotion ? nil : .default, body)
}

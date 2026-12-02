import SwiftUI

// A bar at the top or bottom edge of a view that its scrolling content scrolls clear of (the mini player, the
// selection bar, the offline banner). From iOS 16 (and on the Mac) it's the system's `safeAreaInset`: the content
// scrolls under the bar and its last rows can scroll clear of it. On iOS 15 a `List` (and some `ScrollView`s) ignore a
// `safeAreaInset` given from outside them, most of all across a `NavigationView`, so the bar covers the last (or
// first) rows there (Siggi, 2026-12-02, iPhone X on iOS 15.1). On iOS 15 the bar goes into a `VStack` with the
// content instead: the content ends at the bar, so nothing is ever under it.

extension View {
    /// `content` as a bar at `edge` of this view (see above).
    @ViewBuilder
    func barInset<Bar: View>(edge: VerticalEdge, @ViewBuilder content: () -> Bar) -> some View {
        #if os(iOS)
        if #available(iOS 16, *) {
            safeAreaInset(edge: edge, spacing: 0, content: content)
        } else {
            let bar = content()
            VStack(spacing: 0) {
                if edge == .top { bar }
                self.frame(maxWidth: .infinity, maxHeight: .infinity)
                if edge == .bottom { bar }
            }
        }
        #else
        safeAreaInset(edge: edge, spacing: 0, content: content)
        #endif
    }
}

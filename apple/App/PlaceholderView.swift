import Shared
import SwiftUI

/// Placeholder until the real screens arrive: shows text from `shared`.
struct PlaceholderView: View {
    private let greeting = Greeting().greet()

    var body: some View {
        Text(greeting)
            .font(.title)
            .foregroundColor(.accentColor)
            .multilineTextAlignment(.center)
            .padding()
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .accessibilityIdentifier("greeting")
    }
}

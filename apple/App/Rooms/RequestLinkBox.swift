import Shared
import SwiftUI

// The room view's Request Link box, full builds only (PLAN.md A12): the AppStore configuration leaves this file out
// (project.yml).
/// The Request Link box: the field (Return sends), Request (or Suggest) with the hint, and what happened. A link
/// taken empties the field; a refused one stays for another try.
struct RequestLinkBox: View {
    @ObservedObject var model: FrameModel
    let link: RequestLinkState
    @State private var text = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            TextField(link.placeholder, text: $text)
                .textFieldStyle(.roundedBorder)
                .disableAutocorrection(true)
                #if os(iOS)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                #endif
                .submitLabel(.send)
                .onSubmit(send)
                .accessibilityLabel(link.fieldLabel)
                .accessibilityIdentifier("rv.requestLink.field")
            HStack(alignment: .firstTextBaseline) {
                Text(link.hint).font(.caption).foregroundColor(.secondary)
                    .accessibilityIdentifier("rv.requestLink.hint")
                Spacer(minLength: 8)
                Button(link.buttonLabel, action: send)
                    .buttonStyle(.borderedProminent)
                    .disabled(link.busy || text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("rv.requestLink.send")
            }
            if let s = link.status {
                Text(s).font(.caption).foregroundColor(link.error ? .red : .secondary)
                    .accessibilityIdentifier("rv.requestLink.status")
            }
        }
        .padding(.vertical, 4)
        .onChange(of: link.sent) { _ in text = "" }
        .onChange(of: text) { t in
            if t.count > 2048 { text = String(t.prefix(2048)) }
        }
    }

    private func send() {
        guard !link.busy else { return }
        let t = text
        model.run { $0.roomView.requestLink(link: t) }
    }
}

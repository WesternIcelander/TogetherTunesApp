import Shared
import SwiftUI

// Administration → Settings' online video service box, full builds only (PLAN.md A12): the AppStore configuration
// leaves this file out (project.yml).
/// The online video service box: status, versions, the last update, Update now, Show update log, Test connection.
struct AdminServiceBox: View {
    @StateObject private var model: ServiceBoxModel

    init(vm: ServiceBoxViewModel) {
        _model = StateObject(wrappedValue: ServiceBoxModel(vm: vm))
    }

    var body: some View {
        let b = model.state
        Section {
            AdminMuted(SBR.SERVICE_INTRO)
            Text(b.status).accessibilityIdentifier("admin.service.status")
            ForEach(Array(b.versions.enumerated()), id: \.offset) { i, v in
                AdminSmall("• " + v, id: "admin.service.version.\(i)")
            }
            if let p = b.provider { Text(p).accessibilityIdentifier("admin.service.provider") }
            if let last = b.lastUpdate {
                if b.lastUpdateWarning { AdminError(last, id: "admin.service.last") } else { Text(last).accessibilityIdentifier("admin.service.last") }
            }
            Button(SBR.UPDATE_NOW) { model.vm.updateService() }
                .disabled(!b.canUpdate || b.busy)
                .accessibilityIdentifier("admin.service.update")
            Button(SBR.SHOW_LOG) { model.vm.showServiceLog() }
                .disabled(!b.canShowLog || b.busy)
                .accessibilityIdentifier("admin.service.log")
            Button(SBR.TEST_CONNECTION) { model.vm.testService() }
                .disabled(b.busy)
                .accessibilityIdentifier("admin.service.test")
            if let r = b.result {
                if b.resultOk { Text(r).accessibilityIdentifier("admin.service.result") } else { AdminError(r, id: "admin.service.result") }
            }
            if let log = b.log { LogTextView(text: log, id: "admin.service.logText") }
            if let e = b.error { AdminError(e, id: "admin.service.error") }
        } header: {
            AdminHeading(text: SBR.SERVICE_TITLE, id: "admin.service")
        }
    }
}

/// The service box's texts (shared).
private let SBR = ServiceBoxRules.shared

/// The service box's view model for SwiftUI.
@MainActor
final class ServiceBoxModel: ObservableObject {
    let vm: ServiceBoxViewModel
    @Published private(set) var state: ServiceBoxState
    private var task: Task<Void, Never>?

    init(vm: ServiceBoxViewModel) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await s in vm.state { self?.state = s }
        }
    }

    deinit { task?.cancel() }
}

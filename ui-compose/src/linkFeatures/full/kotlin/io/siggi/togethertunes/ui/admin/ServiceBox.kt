package io.siggi.togethertunes.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.AdminSettingsViewModel
import io.siggi.togethertunes.shared.viewmodel.ServiceBoxViewModel
import io.siggi.togethertunes.shared.viewmodel.ServiceBoxRules as R

// Administration → Settings' online video service box, full builds only (PLAN.md A12).

/** The build's own boxes of Administration → Settings: the online video service box. */
@Composable
internal fun AdminSettingsExtraBoxes(vm: AdminSettingsViewModel) {
    vm.extras.service?.let { ServiceBox(it) }
}

/** The online video service box. */
@Composable
private fun ServiceBox(box: ServiceBoxViewModel) {
    val b by box.state.collectAsState()
    OutlinedCard(Modifier.fillMaxWidth().testTag("admin.service")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(R.SERVICE_TITLE)
            Muted(R.SERVICE_INTRO)
            Text(b.status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.status"))
            for ((i, v) in b.versions.withIndex()) Small("• $v", "admin.service.version.$i")
            b.provider?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.provider")) }
            b.lastUpdate?.let {
                if (b.lastUpdateWarning) ErrorLine(it, "admin.service.last") else Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.last"))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = box::updateService, enabled = b.canUpdate && !b.busy, modifier = Modifier.testTag("admin.service.update")) { Text(R.UPDATE_NOW) }
                OutlinedButton(onClick = box::showServiceLog, enabled = b.canShowLog && !b.busy, modifier = Modifier.testTag("admin.service.log")) { Text(R.SHOW_LOG) }
                OutlinedButton(onClick = box::testService, enabled = !b.busy, modifier = Modifier.testTag("admin.service.test")) { Text(R.TEST_CONNECTION) }
            }
            b.result?.let {
                if (b.resultOk) Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.service.result")) else ErrorLine(it, "admin.service.result")
            }
            b.log?.let { LogText(it, "admin.service.logText") }
            b.error?.let { ErrorLine(it, "admin.service.error") }
        }
    }
}

package io.siggi.togethertunes.ui.encodes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.EncodesViewModel
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.JobRowView
import io.siggi.togethertunes.shared.viewmodel.JobRules
import io.siggi.togethertunes.shared.viewmodel.JobSection
import io.siggi.togethertunes.ui.frame.FrameIcons

// The Encodes screen (the web's `/encodes/`; library-and-ingest.md#encode-jobs-page), drawn from the shared
// EncodesViewModel: running and queued, failed, and finished in the last 24 hours (folded away). The wide layout shows
// it in the middle (the account menu's Encodes) with the web's columns, the narrow one in the Account tab's screen with
// each job's lines stacked. The lists poll while the screen shows.

/** The Encodes screen in the wide layout's middle: the title, then [EncodesContent]. */
@Composable
fun EncodesScreen(vm: EncodesViewModel, title: String, onOpen: (Route) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("middle.title"))
        Spacer(Modifier.size(16.dp))
        EncodesContent(vm, onOpen, wide = true)
    }
}

/** The three lists (in a scrolling column or a list item); polling runs while this is shown. */
@Composable
fun EncodesContent(vm: EncodesViewModel, onOpen: (Route) -> Unit, wide: Boolean) {
    DisposableEffect(vm) {
        vm.show()
        onDispose { vm.hide() }
    }
    val s by vm.state.collectAsState()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (wide) 0.dp else 16.dp).widthIn(max = 1000.dp).testTag("encodes"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Muted(s.intro)
        s.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("encodes.notice")) }
        s.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("encodes.error")) }
        Heading(s.active.heading)
        s.paused?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("encodes.paused")) }
        SectionRows(s.active, vm, onOpen, wide)
        Heading(s.failed.heading)
        SectionRows(s.failed, vm, onOpen, wide)
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button) { vm.setDoneOpen(!s.doneOpen) }
                .semantics { stateDescription = if (s.doneOpen) "Expanded" else "Collapsed" }
                .padding(vertical = 4.dp)
                .testTag("encodes.done.toggle"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (s.doneOpen) FrameIcons.ExpandLess else FrameIcons.ExpandMore, contentDescription = null)
            Spacer(Modifier.size(6.dp))
            Text(s.done.heading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        }
        if (s.doneOpen) SectionRows(s.done, vm, onOpen, wide)
    }
}

@Composable
private fun SectionRows(section: JobSection, vm: EncodesViewModel, onOpen: (Route) -> Unit, wide: Boolean) {
    val tag = "encodes." + section.state
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!section.loaded) Muted(FrameViewModel.LOADING)
        if (section.empty) Text(section.emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("$tag.empty"))
        for (r in section.rows) JobCard(r, vm, onOpen, wide)
        if (section.hasMore) {
            OutlinedButton(onClick = { vm.loadMore(section.state) }, enabled = !section.loadingMore, modifier = Modifier.testTag("$tag.more")) { Text(JobRules.LOAD_MORE) }
        }
    }
}

@Composable
private fun JobCard(r: JobRowView, vm: EncodesViewModel, onOpen: (Route) -> Unit, wide: Boolean) {
    val tag = "encodes.job." + r.id
    OutlinedCard(Modifier.fillMaxWidth().testTag(tag)) {
        if (wide) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(2f)) { ItemCell(r, onOpen, tag) }
                Column(Modifier.weight(1.2f)) { JobCell(r) }
                Column(Modifier.weight(1.5f)) { StateCell(r, tag) }
                Column(Modifier.weight(1.5f)) { TimesCell(r) }
                RetryButton(r, vm, tag)
            }
        } else {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ItemCell(r, onOpen, tag)
                JobCell(r)
                StateCell(r, tag)
                TimesCell(r)
                RetryButton(r, vm, tag)
            }
        }
    }
}

@Composable
private fun ItemCell(r: JobRowView, onOpen: (Route) -> Unit, tag: String) {
    Text(
        r.title,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clickable(role = Role.Button) { onOpen(r.itemRoute) }.testTag("$tag.item"),
    )
    r.artist?.let { Small(it) }
}

@Composable
private fun JobCell(r: JobRowView) {
    Text(r.kind, style = MaterialTheme.typography.bodyMedium)
    if (r.tier.isNotEmpty()) Small(r.tier)
}

@Composable
private fun StateCell(r: JobRowView, tag: String) {
    Text(r.state, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("$tag.state"))
    r.progress?.let { p ->
        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("$tag.progress"))
    }
    r.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("$tag.error")) }
}

@Composable
private fun TimesCell(r: JobRowView) {
    for (line in r.times) Small(line)
}

@Composable
private fun RetryButton(r: JobRowView, vm: EncodesViewModel, tag: String) {
    if (!r.canRetry) return
    TextButton(onClick = { vm.retry(r.id) }, enabled = !r.retrying, modifier = Modifier.testTag("$tag.retry")) { Text(JobRules.RETRY) }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Small(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

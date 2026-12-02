package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.offline.NOT_ON_DEVICE
import io.siggi.togethertunes.shared.viewmodel.LibraryRow
import io.siggi.togethertunes.shared.viewmodel.OfflineBadge
import io.siggi.togethertunes.shared.viewmodel.OfflineBadgeKind
import io.siggi.togethertunes.shared.viewmodel.OfflineRules
import io.siggi.togethertunes.shared.viewmodel.OfflineToggle
import io.siggi.togethertunes.ui.LocalDeviceAvailability
import io.siggi.togethertunes.ui.LocalTTColours

// The offline parts of the library lists (PLAN.md A10 "Offline UI"): a playlist's "Available offline" switch with its
// video option and download progress (in the header), the rows' offline / cached badges, and rows greyed out while
// offline when their song isn't on the device. The texts and rules are the shared OfflineRules'.

/** The "Available offline" switch of an own playlist or Liked Songs, its video option and its progress while on. */
@Composable
internal fun OfflineSwitch(toggle: OfflineToggle, actions: LibraryListActions) {
    Column(Modifier.padding(top = 8.dp).widthIn(max = 520.dp).testTag("list.offline")) {
        FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = toggle.on,
                    onCheckedChange = { actions.setAvailableOffline(it) },
                    modifier = Modifier.semantics { contentDescription = OfflineRules.AVAILABLE_OFFLINE }.testTag("list.offline.switch"),
                )
                Spacer(Modifier.width(12.dp))
                Text(OfflineRules.AVAILABLE_OFFLINE, style = MaterialTheme.typography.bodyMedium)
            }
            if (toggle.on) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = toggle.video,
                        onCheckedChange = { actions.setOfflineVideo(it) },
                        modifier = Modifier.semantics { contentDescription = OfflineRules.VIDEO }.testTag("list.offline.video"),
                    )
                    Text(OfflineRules.VIDEO, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                }
            }
        }
        if (toggle.on) {
            OfflineRules.progressText(toggle.status)?.let { t ->
                Text(t, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("list.offline.progress"))
            }
            OfflineRules.progress(toggle.status)?.let { p ->
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("list.offline.bar"))
            }
        }
    }
}

/** [row]'s badge: its offline playlists' status, else a cached copy ([LocalDeviceAvailability]); null: none. */
@Composable
internal fun rowBadge(row: LibraryRow, actions: LibraryListActions): OfflineBadge? {
    val items = actions.offlineItems?.collectAsState()?.value.orEmpty()
    val local = LocalDeviceAvailability.current.local
    return OfflineRules.badge(row.itemId, items, local)
}

/** A row's small badge ("Offline", "42 %", "Cached", …). */
@Composable
internal fun OfflineBadgeView(badge: OfflineBadge, key: String) {
    val colours = MaterialTheme.colorScheme
    val (bg, fg) = when (badge.kind) {
        OfflineBadgeKind.OFFLINE -> LocalTTColours.current.accent.copy(alpha = 0.16f) to LocalTTColours.current.accent
        OfflineBadgeKind.DOWNLOADING, OfflineBadgeKind.WAITING -> colours.secondaryContainer to colours.onSecondaryContainer
        OfflineBadgeKind.UNAVAILABLE -> colours.errorContainer to colours.onErrorContainer
        OfflineBadgeKind.CACHED -> Color.Transparent to colours.onSurfaceVariant
    }
    Surface(
        color = bg,
        contentColor = fg,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.padding(horizontal = 4.dp).semantics { contentDescription = badge.description }.testTag("list.badge.$key"),
    ) {
        Text(badge.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

/** Greyed out while offline when [row]'s song isn't on the device (it can't be played or queued). */
@Composable
internal fun Modifier.greyedOut(row: LibraryRow): Modifier {
    if (!LocalDeviceAvailability.current.greyed(row.itemId)) return this
    return this.alpha(GREYED_ALPHA).semantics { stateDescription = NOT_ON_DEVICE }
}

private const val GREYED_ALPHA = 0.38f

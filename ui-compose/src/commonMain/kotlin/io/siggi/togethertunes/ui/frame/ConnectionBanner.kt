package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.ConnectionState

// The offline banner (PLAN.md A10 "Offline detection"): under the header (wide) or the top bar (narrow) while the
// server can't be reached ("You're offline. Playing what's on this device.", after a few seconds), and the room's line
// while its fork plays ("Reconnecting…" / "Waiting for the connection…") with "Switch to alone mode".

/** The banner for [connection] (nothing while it's null: online and the room live). */
@Composable
fun ConnectionBanner(connection: ConnectionState?, onSwitchToAlone: () -> Unit) {
    val c = connection ?: return
    val room = c.roomText
    if (!c.banner && room == null) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("frame.offline"),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (c.banner) {
                Text(c.bannerText, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("frame.offline.text"))
            }
            if (room != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(room, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("frame.offline.room"))
                    if (c.switchToAlone) {
                        OutlinedButton(onClick = onSwitchToAlone, modifier = Modifier.testTag("frame.offline.switchToAlone")) {
                            Text(c.switchToAloneLabel)
                        }
                    }
                }
            }
        }
    }
}

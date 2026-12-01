package io.siggi.togethertunes.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.presence.PresenceController
import io.siggi.togethertunes.shared.presence.PresenceSetting
import io.siggi.togethertunes.shared.viewmodel.DiscordStatusLabels

/**
 * The Discord status (PLAN.md A9): the desktop app provides its controller when the application ID is set; null
 * elsewhere (Android, and a desktop build without one), so Settings shows no switch.
 */
val LocalDiscordStatus = staticCompositionLocalOf<PresenceController?> { null }

/** Settings → Preferences: "Show what's playing on Discord" (a per-device setting; never set counts as off here). */
@Composable
fun DiscordStatusSetting(controller: PresenceController) {
    val setting by controller.setting.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("settings.discord")) { // not-ui: a test tag
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(
                checked = setting == PresenceSetting.ON,
                onCheckedChange = controller::setEnabled,
                modifier = Modifier.testTag("settings.discord.switch"), // not-ui: a test tag
            )
            Spacer(Modifier.width(12.dp))
            Text(DiscordStatusLabels.SETTING)
        }
        Text(DiscordStatusLabels.HINT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

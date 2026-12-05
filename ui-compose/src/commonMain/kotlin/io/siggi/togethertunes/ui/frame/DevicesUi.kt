package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.room.DeviceChecked
import io.siggi.togethertunes.shared.room.DeviceMark
import io.siggi.togethertunes.shared.viewmodel.DevicesState
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.ui.icons.TTIcon

// Play on several devices (ui.md "Play on several devices"; the web's frame.ts #wireDevices): the devices button beside
// the media controls (the wide player bar, left of mute; the narrow Now Playing screen, right of the controls) and its
// list: "Play on several devices at once", the platform's picker for a speaker or TV (Android's system output switcher
// where there is one), then one row per device with its name, "This device" or the room under it, and a check (it
// plays) or a dash (this device plays, but in another window). A popover on the wide layout, a bottom sheet on a phone.

/**
 * The platform's own picker for where the sound goes (Android 14+: the system output switcher), opened from the devices
 * list's "Play on a speaker or TV…"; null: none (desktop, older Android).
 */
val LocalPlaybackTarget = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * The devices button ([devices] from the player bar's state; nothing when null): opens the list as a dropdown, or as a
 * bottom sheet when [sheet]. [tag] is the button's test tag (`pb.devices`, `narrow.np.devices`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DevicesButton(
    devices: DevicesState?,
    actions: FrameActions,
    sheet: Boolean,
    tag: String,
    size: Dp,
    onMenuOpen: (Boolean) -> Unit = {},
) {
    if (devices == null) return
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(open) { onMenuOpen(open) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag(tag)) {
            TTIcon(IconName.DEVICE_SELECTOR, contentDescription = devices.title, size = size)
        }
        if (!sheet) {
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.testTag("devices.menu")) {
                DevicesList(devices, actions, onClose = { open = false }, Modifier.widthIn(min = 260.dp, max = 360.dp))
            }
        }
    }
    if (sheet && open) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { open = false }, sheetState = state, modifier = Modifier.testTag("devices.sheet")) {
            Text(
                devices.title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            DevicesList(devices, actions, onClose = { open = false }, Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp))
        }
    }
}

/** The list itself: the switch, the platform's picker, the devices. */
@Composable
private fun DevicesList(devices: DevicesState, actions: FrameActions, onClose: () -> Unit, modifier: Modifier) {
    val target = LocalPlaybackTarget.current
    Column(modifier.testTag("devices.list")) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Switch) { actions.setMultiOutput(!devices.multiOutput) }
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("devices.multi"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(devices.multiLabel, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Switch(checked = devices.multiOutput, onCheckedChange = { actions.setMultiOutput(it) })
        }
        if (target != null && devices.playbackTarget) {
            TextButton(
                onClick = {
                    onClose()
                    target()
                },
                modifier = Modifier.padding(horizontal = 4.dp).testTag("devices.target"),
            ) { Text(devices.playbackTargetLabel) }
        }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        for (row in devices.rows) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = !row.inert, role = Role.Checkbox) { actions.tapDevice(row.deviceId) }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = row.label
                        toggleableState = when (row.checked) {
                            DeviceChecked.TRUE -> ToggleableState.On
                            DeviceChecked.FALSE -> ToggleableState.Off
                            DeviceChecked.MIXED -> ToggleableState.Indeterminate
                        }
                        stateDescription = row.label
                    }
                    .testTag("devices.row." + row.deviceId),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (row.subtitle.isNotEmpty()) {
                        Text(row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    val mark = when (row.mark) {
                        DeviceMark.CHECK -> "✓"
                        DeviceMark.DASH -> "–"
                        DeviceMark.NONE -> ""
                    }
                    if (mark.isNotEmpty()) {
                        Text(mark, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("devices.mark." + row.deviceId))
                    }
                }
            }
        }
    }
}

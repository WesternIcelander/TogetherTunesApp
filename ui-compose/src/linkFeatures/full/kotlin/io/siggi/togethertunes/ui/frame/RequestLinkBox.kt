package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.QuickOutputAction
import io.siggi.togethertunes.shared.viewmodel.RequestLinkState
import io.siggi.togethertunes.shared.viewmodel.RoomViewModel
import io.siggi.togethertunes.shared.viewmodel.RoomViewState
import io.siggi.togethertunes.shared.viewmodel.requestLink
import io.siggi.togethertunes.shared.viewmodel.roomViewColumns
import io.siggi.togethertunes.shared.viewmodel.roomViewVideoFixed
import io.siggi.togethertunes.shared.viewmodel.roomViewVideoMaxHeight

// The room view's Request Link box, full builds only (PLAN.md A12).

/** The room view's own boxes of this build: Request Link. */
@Composable
internal fun RoomViewExtraBoxes(rv: RoomViewState, vm: RoomViewModel?) {
    rv.extras.requestLink?.let { RequestLinkBox(it, vm) }
}

/** The Request Link box: the field, Request (or Suggest), the hint, and what happened. */
@Composable
private fun RequestLinkBox(link: RequestLinkState, vm: RoomViewModel?) {
    var text by remember { mutableStateOf("") }
    // A link taken empties the field (a refused one stays for another try).
    var seen by remember { mutableStateOf(link.sent) }
    if (link.sent != seen) {
        seen = link.sent
        text = ""
    }
    val send = { if (!link.busy) vm?.requestLink(text) }
    Column(Modifier.fillMaxWidth().testTag("rv.requestLink")) {
        Text(link.heading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(2048) },
            singleLine = true,
            placeholder = { Text(link.placeholder) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = link.fieldLabel }.testTag("rv.requestLink.field")
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                        send()
                        true
                    } else {
                        false
                    }
                },
        )
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(link.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).testTag("rv.requestLink.hint"))
            Button(onClick = { send() }, enabled = !link.busy && text.isNotBlank(), modifier = Modifier.testTag("rv.requestLink.send")) {
                Text(link.buttonLabel)
            }
        }
        link.status?.let { s ->
            Text(s, style = MaterialTheme.typography.bodySmall,
                color = if (link.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp).testTag("rv.requestLink.status"))
        }
    }
}
